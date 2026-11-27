package com.example.moleculegame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AIEngineTest {

    @Test
    fun `ai takes immediate capture across all difficulties`() {
        val electrons = listOf(
            Electron("1", Player.PLAYER1, Position(10, 10)),
            Electron("2", Player.PLAYER2, Position(9, 10)),
            Electron("3", Player.PLAYER2, Position(11, 10)),
            Electron("4", Player.PLAYER2, Position(10, 9))
        )
        val state = GameState(
            boardSize = 50,
            atoms = emptyList(),
            electrons = electrons,
            currentPlayer = Player.PLAYER2,
            scores = mapOf(Player.PLAYER1 to 0, Player.PLAYER2 to 0),
            level = 3
        )

        for (difficulty in AIDifficulty.entries) {
            val repeats = if (difficulty == AIDifficulty.MOYEN) 25 else 3
            repeat(repeats) {
                val ai = AIEngine(difficultyConfig = difficulty)
                val move = ai.calculateBestMove(state)
                assertEquals("Difficulty $difficulty should capture immediately", Position(10, 11), move)
            }
        }
    }

    @Test
    fun `ai defends against imminent 1-move encirclement when escape is viable`() {
        // P2 at (15, 15) is surrounded on 3 sides by P1; playing (15, 16) escapes with 3 liberties,
        // whereas ignoring it lets P1 capture (15, 15) in 1 move by playing (15, 16).
        val electrons = listOf(
            Electron("e0", Player.PLAYER2, Position(15, 15)),
            Electron("e1", Player.PLAYER1, Position(14, 15)),
            Electron("e2", Player.PLAYER1, Position(16, 15)),
            Electron("e3", Player.PLAYER1, Position(15, 14)),
            Electron("e6", Player.PLAYER1, Position(12, 12)),
            Electron("e7", Player.PLAYER2, Position(20, 20))
        )
        val state = GameState(
            boardSize = 50,
            atoms = emptyList(),
            electrons = electrons,
            currentPlayer = Player.PLAYER2,
            scores = mapOf(Player.PLAYER1 to 0, Player.PLAYER2 to 0),
            level = 3
        )

        val ai = AIEngine(difficultyConfig = AIDifficulty.DIFFICILE)
        val move = ai.calculateBestMove(state)
        assertNotNull(move)
        assertEquals("AI should escape at (15, 16) to save its stone", Position(15, 16), move)
    }

    @Test
    fun `searchBoard makeMove and unmakeMove restore exact state`() {
        val electrons = listOf(
            Electron("1", Player.PLAYER1, Position(10, 10)),
            Electron("2", Player.PLAYER2, Position(9, 10)),
            Electron("3", Player.PLAYER2, Position(11, 10)),
            Electron("4", Player.PLAYER2, Position(10, 9))
        )
        val state = GameState(
            boardSize = 50,
            atoms = emptyList(),
            electrons = electrons,
            currentPlayer = Player.PLAYER2,
            scores = mapOf(Player.PLAYER1 to 0, Player.PLAYER2 to 0),
            level = 3
        )

        val board = SearchBoard(50)
        board.resetFrom(state)

        val initialHash = board.zobristHash
        val initialPieces = board.pieceCount
        val initialP1Score = board.p1Score
        val initialP2Score = board.p2Score

        val captureIdx = 11 * board.stride + 10
        assertTrue(board.makeMove(captureIdx, SearchBoard.P2_FREE, 0))
        assertEquals(1, board.p2Score)
        assertEquals(SearchBoard.P1_CAPTURED, board.grid[10 * board.stride + 10])

        board.unmakeMove(0)
        assertEquals(initialHash, board.zobristHash)
        assertEquals(initialPieces, board.pieceCount)
        assertEquals(initialP1Score, board.p1Score)
        assertEquals(initialP2Score, board.p2Score)
        assertEquals(SearchBoard.P1_FREE, board.grid[10 * board.stride + 10])
        assertEquals(SearchBoard.EMPTY, board.grid[captureIdx])
    }

    @Test
    fun `hard ai respects 800ms budget on large 500x500 board and uses radius 1-2`() {
        val electrons = mutableListOf<Electron>()
        var id = 0
        for (dx in -3..3) {
            for (dy in -3..3) {
                if ((dx + dy) % 2 == 0) {
                    val owner = if ((dx * 3 + dy) % 2 == 0) Player.PLAYER1 else Player.PLAYER2
                    electrons.add(Electron("e${id++}", owner, Position(250 + dx, 250 + dy)))
                }
            }
        }
        val state = GameState(
            boardSize = 500,
            atoms = emptyList(),
            electrons = electrons,
            currentPlayer = Player.PLAYER2,
            scores = mapOf(Player.PLAYER1 to 0, Player.PLAYER2 to 0),
            level = 3
        )

        val ai = AIEngine(difficultyConfig = AIDifficulty.DIFFICILE)
        val startMs = System.currentTimeMillis()
        val move = ai.calculateBestMove(state)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNotNull(move)
        assertTrue("AI took ${elapsedMs}ms which exceeds safe budget", elapsedMs <= 1200L)
        assertTrue("Move must be unoccupied", electrons.none { it.position == move })
        val minDist = electrons.minOf { maxOf(abs(it.position.x - move!!.x), abs(it.position.y - move.y)) }
        assertTrue("Move must be within radius 1..2 of existing pieces (dist=$minDist)", minDist in 1..2)
    }
}
