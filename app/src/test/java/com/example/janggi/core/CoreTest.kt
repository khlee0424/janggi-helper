package com.example.janggi.core

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private fun frame(name: String): Frame {
        val io = Class.forName("javax.imageio.ImageIO")
        val img = io.getMethod("read", java.io.InputStream::class.java).invoke(null, javaClass.getResourceAsStream("/$name"))
        val cls = img.javaClass
        val w = cls.getMethod("getWidth").invoke(img) as Int
        val h = cls.getMethod("getHeight").invoke(img) as Int
        val px = IntArray(w * h)
        cls.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
            .invoke(img, 0, 0, w, h, px, 0, w)
        return ArrayFrame(w, h, px)
    }

    @Test fun gridDetected() {
        val (g, err) = Vision.detectGrid(frame("start.jpg"))
        assertNotNull(err, g)
        println("GRID ${g!!.x0} ${g.y0} ${g.dx} ${g.dy}")
        assertEquals(27f, g.x0, 2f); assertEquals(177f, g.y0, 2f)
        assertEquals(59.5f, g.dx, 1f); assertEquals(52.7f, g.dy, 1f)
    }

    /** 내장 템플릿 생성: 초기 배치 스크린샷(상차림 상마상마/상마상마)에서 학습해 /tmp/templates.txt 로 출력 */
    @Test fun zGenerateTemplates() {
        val f = frame("start.jpg")
        val g = Vision.detectGrid(f).first!!
        val t = Vision.learnTemplates(f, g, "EHEH", "EHEH")
        val sb = StringBuilder()
        for (k in t.indices) t[k]?.let { sb.append("$k:").append(it.joinToString(",") { v -> "%.3f".format(v) }).append("\n") }
        java.io.File("/tmp/templates.txt").writeText(sb.toString())
    }

    private fun recog(name: String): Recognition {
        val f = frame(name)
        val (g, err) = Vision.detectGrid(f)
        assertNotNull("$name: $err", g)
        println("RGRID $name ${g!!.x0} ${g.y0} ${g.dx} ${g.dy}")
        val (r, rf) = Vision.recognize(f, GridInfo(f.width, f.height, g!!, Vision.RF))
        println("RECOG $name rf=$rf total=${r.totalDist} err=${r.err}")
        return r
    }

    @Test fun recognizeInitialAnyScale() {
        val exp = Layouts.initial("EHEH", "EHEH", HAN)
        for (n in listOf("start.jpg", "start_mid.jpg", "start_big.jpg")) {
            val r = recog(n)
            assertNotNull("$n: ${r.err}", r.board)
            assertArrayEquals(n, exp, r.board)
            assertEquals(HAN, r.bottom)
        }
    }

    /** 화면 픽셀 블록을 복사해 중반 국면을 합성 (기물 이동 + 제거) */
    @Test fun recognizeSyntheticMiddlegame() {
        val f0 = frame("start.jpg")
        val g = Vision.detectGrid(f0).first!!
        val w = f0.width; val h = f0.height
        val px = IntArray(w * h) { f0.pixel(it % w, it / w) }
        fun copy(sr: Int, sc: Int, dr: Int, dc: Int) {
            val hw = (g.dx / 2).toInt() - 1; val hh = (g.dy / 2).toInt() - 1
            for (y in -hh..hh) for (x in -hw..hw)
                px[(g.cy(dr).toInt() + y) * w + g.cx(dc).toInt() + x] = f0.pixel(g.cx(sc).toInt() + x, g.cy(sr).toInt() + y)
        }
        fun clear(r: Int, c: Int) = copy(5, 2, r, c)
        fun move(sr: Int, sc: Int, dr: Int, dc: Int) { copy(sr, sc, dr, dc); clear(sr, sc) }
        val exp = Layouts.initial("EHEH", "EHEH", HAN)
        fun emove(sr: Int, sc: Int, dr: Int, dc: Int) { exp[dr * 9 + dc] = exp[sr * 9 + sc]; exp[sr * 9 + sc] = 0 }
        move(7, 1, 4, 1); emove(7, 1, 4, 1)
        move(3, 4, 4, 4); emove(3, 4, 4, 4)
        move(9, 0, 5, 0); emove(9, 0, 5, 0)       // 차 전진
        clear(0, 3); exp[0 * 9 + 3] = 0            // 사 제거
        clear(6, 2); exp[6 * 9 + 2] = 0            // 병 제거
        clear(0, 8); exp[0 * 9 + 8] = 0            // 초 차 제거
        val f = ArrayFrame(w, h, px)
        val (g2, err) = Vision.detectGrid(f)
        assertNotNull(err, g2)
        val (r, _) = Vision.recognize(f, GridInfo(w, h, g2!!, Vision.RF))
        assertNotNull(r.err, r.board)
        assertArrayEquals(exp, r.board)
    }

    @Test fun nonBoardScreenRejected() {
        val w = 300; val h = 600
        val f = ArrayFrame(w, h, IntArray(w * h) { 0xFF202020.toInt() })
        assertNull(Vision.detectGrid(f).first)
    }

    @Test fun engineTakesHangingRook() {
        val p = Position(IntArray(90), HAN)
        // 한(아래) 차가 (9,0), 초 차가 (5,0) 무방비; 양쪽 궁
        p.sq[8 * 9 + 4] = -PK; p.sq[1 * 9 + 4] = PK
        p.sq[9 * 9 + 0] = -PR; p.sq[5 * 9 + 0] = PR
        val r = Engine().search(p, HAN, 500)!!
        assertEquals(9 * 9, moveFrom(r.move)); assertEquals(5 * 9, moveTo(r.move))
    }

    @Test fun engineInitial() {
        val p = Position(Layouts.initial("EHEH", "EHEH", HAN), HAN)
        val buf = IntArray(160)
        val n = MoveGen.gen(p, HAN, buf, false)
        println("initial moves for HAN: $n")
        val t = System.currentTimeMillis()
        val r = Engine().search(p, HAN, 1500)!!
        println("best ${moveFrom(r.move)}->${moveTo(r.move)} score=${r.score} depth=${r.depth} in ${System.currentTimeMillis() - t}ms")
        assertTrue(n in 20..45)
    }
}
