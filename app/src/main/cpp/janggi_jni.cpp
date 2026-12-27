#include <jni.h>
#include <algorithm>
#include <cstdlib>
#include <map>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "bitboard.h"
#include "endgame.h"
#include "engine.h"
#include "misc.h"
#include "piece.h"
#include "position.h"
#include "psqt.h"
#include "search.h"
#include "syzygy/tbprobe.h"
#include "thread.h"
#include "tt.h"
#include "tune.h"
#include "uci.h"
#include "variant.h"

using namespace Stockfish;

namespace {

std::mutex gInitMutex;
std::mutex gSearchMutex;
bool gCoreInitialized = false;
bool gAtExitRegistered = false;
Engine* gEngine = nullptr;

struct PvLine {
    int multiPv = 0;
    int depth = 0;
    std::string score;
    std::string firstMove;
    std::string pv;
};

std::vector<std::string> splitTokens(const std::string& s) {
    std::istringstream iss(s);
    std::vector<std::string> out;
    std::string tok;
    while (iss >> tok) out.push_back(tok);
    return out;
}

void shutdownCleanly() {
    std::lock_guard<std::mutex> lock1(gInitMutex);
    if (gEngine) {
        gEngine->stop();
        std::lock_guard<std::mutex> lock2(gSearchMutex);
        gEngine->wait_for_search_finished();
        // Destroy worker threads BEFORE deleting gEngine (workers hold references to Engine state)
        Threads.destroy();
        mainEngine = nullptr;
        delete gEngine;
        gEngine = nullptr;
    }
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_janggi_core_FairyStockfish_nativeInit(
    JNIEnv* env, jobject /*thiz*/, jstring nnuePathJ, jint threads, jint hashMb) {
    std::lock_guard<std::mutex> lock(gInitMutex);
    const char* nnueChars = env->GetStringUTFChars(nnuePathJ, nullptr);
    std::string nnuePath = nnueChars ? nnueChars : "";
    if (nnueChars) env->ReleaseStringUTFChars(nnuePathJ, nnueChars);

    if (!gCoreInitialized) {
        pieceMap.init();
        variants.init();
        char arg0[] = "fairystockfish";
        char* argv[] = {arg0, nullptr};
        CommandLine::init(1, argv);
        UCI::init(Options);
        Tune::init(Options);
        PSQT::init(variants.find(Options["UCI_Variant"])->second);
        Bitboards::init();
        Position::init();
        Bitbases::init();
        Endgames::init();
        gCoreInitialized = true;
    }
    if (!gAtExitRegistered) {
        std::atexit(shutdownCleanly);
        gAtExitRegistered = true;
    }
    if (!gEngine) {
        gEngine = new Engine();
        mainEngine = gEngine;
    }

    gEngine->stop();
    gEngine->wait_for_search_finished();

    Options["UCI_Variant"] = std::string("janggimodern");
    Options["Threads"] = std::to_string(std::max(1, int(threads)));
    Options["Hash"] = std::to_string(std::max(16, int(hashMb)));
    Options["Use NNUE"] = std::string("true");
    if (!nnuePath.empty()) {
        Options["EvalFile"] = nnuePath;
    }
    gEngine->load_networks();
    gEngine->resize_threads();
    gEngine->search_clear();
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_example_janggi_core_FairyStockfish_nativeNewGame(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(gSearchMutex);
    if (gEngine) {
        gEngine->stop();
        gEngine->wait_for_search_finished();
        gEngine->search_clear();
    }
}

JNIEXPORT void JNICALL
Java_com_example_janggi_core_FairyStockfish_nativeStop(JNIEnv*, jobject) {
    if (mainEngine) {
        mainEngine->stop();
    }
}

JNIEXPORT jstring JNICALL
Java_com_example_janggi_core_FairyStockfish_nativeSearch(
    JNIEnv* env, jobject /*thiz*/,
    jstring fenJ, jstring historyMovesJ, jstring banMovesJ,
    jint multiPv, jint moveTimeMs, jint maxDepth) {
    if (!gEngine) {
        return env->NewStringUTF("");
    }
    const char* fenC = env->GetStringUTFChars(fenJ, nullptr);
    const char* histC = env->GetStringUTFChars(historyMovesJ, nullptr);
    const char* banC = env->GetStringUTFChars(banMovesJ, nullptr);
    std::string fen = fenC ? fenC : "";
    std::string histStr = histC ? histC : "";
    std::string banStr = banC ? banC : "";
    if (fenC) env->ReleaseStringUTFChars(fenJ, fenC);
    if (histC) env->ReleaseStringUTFChars(historyMovesJ, histC);
    if (banC) env->ReleaseStringUTFChars(banMovesJ, banC);

    gEngine->stop();
    std::lock_guard<std::mutex> lock(gSearchMutex);
    if (!gEngine) return env->NewStringUTF("");
    gEngine->wait_for_search_finished();

    int wantedPv = std::max(1, int(multiPv));
    Options["MultiPV"] = std::to_string(wantedPv);

    std::vector<std::string> histMoves = splitTokens(histStr);
    gEngine->set_position(fen, histMoves, false);

    Search::LimitsType limits;
    limits.startTime = now();
    if (moveTimeMs > 0) limits.movetime = moveTimeMs;
    if (maxDepth > 0) limits.depth = maxDepth;

    for (std::string& bm : splitTokens(banStr)) {
        Move m = UCI::to_move(gEngine->position(), bm);
        if (m != MOVE_NONE) {
            limits.banmoves.push_back(m);
        }
    }

    std::map<int, PvLine> latestByPv;
    std::string fallbackBest;

    gEngine->set_on_update_no_moves([](const Engine::InfoShort&) {});
    gEngine->set_on_iter([](const Engine::InfoIter&) {});
    gEngine->set_on_verify_networks([](std::string_view) {});
    gEngine->set_on_update_full([&](const Engine::InfoFull& info) {
        int idx = int(info.multiPV);
        if (idx < 1 || idx > wantedPv) return;
        std::string pvStr(info.pv);
        std::istringstream pvs(pvStr);
        std::string first;
        pvs >> first;
        if (first.empty() || first == "(none)") return;
        PvLine line;
        line.multiPv = idx;
        line.depth = info.depth;
        line.score = UCI::value(info.score);
        line.firstMove = first;
        line.pv = pvStr;
        latestByPv[idx] = std::move(line);
    });
    gEngine->set_on_bestmove([&](std::string_view best, std::string_view) {
        fallbackBest = std::string(best);
    });

    gEngine->go(limits);
    gEngine->wait_for_search_finished();

    std::ostringstream out;
    for (const auto& kv : latestByPv) {
        const PvLine& l = kv.second;
        out << l.multiPv << '\t' << l.depth << '\t' << l.score << '\t'
            << l.firstMove << '\t' << l.pv << '\n';
    }
    if (latestByPv.empty() && !fallbackBest.empty() && fallbackBest != "(none)") {
        out << "1\t1\tcp 0\t" << fallbackBest << '\t' << fallbackBest << '\n';
    }
    return env->NewStringUTF(out.str().c_str());
}

}  // extern "C"
