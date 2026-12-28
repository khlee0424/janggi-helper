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
#include "movegen.h"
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
bool gEngineReady = false;
std::string gLoadedNnuePath;
int gLoadedThreads = 0;
int gLoadedHashMb = 0;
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

void clearEngineCallbacks() {
    if (!gEngine) return;
    gEngine->set_on_update_no_moves([](const Engine::InfoShort&) {});
    gEngine->set_on_iter([](const Engine::InfoIter&) {});
    gEngine->set_on_verify_networks([](std::string_view) {});
    gEngine->set_on_update_full([](const Engine::InfoFull&) {});
    gEngine->set_on_bestmove([](std::string_view, std::string_view) {});
}

void shutdownCleanly() {
    std::lock_guard<std::mutex> lock1(gInitMutex);
    if (gEngine) {
        gEngine->stop();
        std::lock_guard<std::mutex> lock2(gSearchMutex);
        gEngine->wait_for_search_finished();
        clearEngineCallbacks();
        // Destroy worker threads BEFORE deleting gEngine (workers hold references to Engine state)
        Threads.destroy();
        mainEngine = nullptr;
        delete gEngine;
        gEngine = nullptr;
        gEngineReady = false;
        gLoadedThreads = 0;
        gLoadedHashMb = 0;
    }
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_janggi_core_FairyStockfish_nativeInit(
    JNIEnv* env, jobject /*thiz*/, jstring nnuePathJ, jint threads, jint hashMb) {
    std::lock_guard<std::mutex> lock1(gInitMutex);
    const char* nnueChars = env->GetStringUTFChars(nnuePathJ, nullptr);
    std::string nnuePath = nnueChars ? nnueChars : "";
    if (nnueChars) env->ReleaseStringUTFChars(nnuePathJ, nnueChars);

    int wantedThreads = std::max(1, int(threads));
    int wantedHash = std::max(16, int(hashMb));

    // Stop any running search BEFORE acquiring gSearchMutex so restart never deadlocks or races.
    if (gEngine) {
        gEngine->stop();
    }
    std::lock_guard<std::mutex> lock2(gSearchMutex);

    if (gEngine && gEngineReady && gLoadedNnuePath == nnuePath) {
        // Already initialized in this process (e.g. after service stop & restart):
        // avoid tearing down/rebuilding NNUE needlessly, only resize threads/hash if changed.
        gEngine->wait_for_search_finished();
        clearEngineCallbacks();
        Options["Move Overhead"] = std::string("0");
        if (gLoadedThreads != wantedThreads) {
            Options["Threads"] = std::to_string(wantedThreads);
            gEngine->resize_threads();
            gLoadedThreads = wantedThreads;
        }
        if (gLoadedHashMb != wantedHash) {
            Options["Hash"] = std::to_string(wantedHash);
            gEngine->set_tt_size(size_t(wantedHash));
            gLoadedHashMb = wantedHash;
        }
        gEngine->search_clear();
        return JNI_TRUE;
    }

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
    clearEngineCallbacks();

    Options["UCI_Variant"] = std::string("janggimodern");
    Options["Threads"] = std::to_string(wantedThreads);
    Options["Hash"] = std::to_string(wantedHash);
    Options["Move Overhead"] = std::string("0");
    Options["Use NNUE"] = std::string("true");
    if (!nnuePath.empty()) {
        Options["EvalFile"] = nnuePath;
    }
    gEngine->load_networks();
    gEngine->resize_threads();
    gEngine->search_clear();
    gLoadedNnuePath = nnuePath;
    gLoadedThreads = wantedThreads;
    gLoadedHashMb = wantedHash;
    gEngineReady = true;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_example_janggi_core_FairyStockfish_nativeNewGame(JNIEnv*, jobject) {
    if (gEngine) gEngine->stop();
    std::lock_guard<std::mutex> lock(gSearchMutex);
    if (gEngine) {
        gEngine->stop();
        gEngine->wait_for_search_finished();
        clearEngineCallbacks();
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
    const char* fenC = env->GetStringUTFChars(fenJ, nullptr);
    const char* histC = env->GetStringUTFChars(historyMovesJ, nullptr);
    const char* banC = env->GetStringUTFChars(banMovesJ, nullptr);
    std::string fen = fenC ? fenC : "";
    std::string histStr = histC ? histC : "";
    std::string banStr = banC ? banC : "";
    if (fenC) env->ReleaseStringUTFChars(fenJ, fenC);
    if (histC) env->ReleaseStringUTFChars(historyMovesJ, histC);
    if (banC) env->ReleaseStringUTFChars(banMovesJ, banC);

    if (gEngine) gEngine->stop();
    std::lock_guard<std::mutex> lock(gSearchMutex);
    if (!gEngine || !gEngineReady) return env->NewStringUTF("");
    gEngine->wait_for_search_finished();

    std::vector<std::string> histMoves = splitTokens(histStr);
    gEngine->set_position(fen, histMoves, false);

    // Verify all history moves were applied: if any move was rejected by UCI::to_move,
    // game_ply() will not match histMoves.size(). Return empty so caller retries with direct FEN.
    if (!histMoves.empty()) {
        int expectedPly = int(histMoves.size());
        // FEN ends with "... 0 1" so base ply is 0 (white) or 1 (black)
        int actualPly = gEngine->position().game_ply();
        if (actualPly < expectedPly) {
            return env->NewStringUTF("");
        }
    }

    // Check legal moves before searching.
    MoveList<LEGAL> legal(gEngine->position());
    if (legal.size() == 0) {
        return env->NewStringUTF("");
    }

    int wantedPv = std::max(1, std::min(int(multiPv), int(legal.size())));
    Options["MultiPV"] = std::to_string(wantedPv);

    Search::LimitsType limits;
    limits.startTime = now();
    if (moveTimeMs > 0) limits.movetime = moveTimeMs;
    if (maxDepth > 0) limits.depth = maxDepth;

    std::vector<Move> banned;
    for (std::string& bm : splitTokens(banStr)) {
        Move m = UCI::to_move(gEngine->position(), bm);
        if (m != MOVE_NONE && std::find(banned.begin(), banned.end(), m) == banned.end()) {
            banned.push_back(m);
        }
    }
    // Never ban all legal moves (e.g. forced check evasion under perpetual check).
    size_t unbannedLegal = 0;
    for (const auto& m : legal) {
        if (std::find(banned.begin(), banned.end(), Move(m)) == banned.end()) {
            unbannedLegal++;
        }
    }
    if (unbannedLegal > 0) {
        limits.banmoves = std::move(banned);
        wantedPv = std::max(1, std::min(wantedPv, int(unbannedLegal)));
        Options["MultiPV"] = std::to_string(wantedPv);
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
    clearEngineCallbacks();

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
