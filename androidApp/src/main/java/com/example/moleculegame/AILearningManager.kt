package com.example.moleculegame

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class AIWeights(
    var captureWeight: Double = 15000.0,
    var defenseWeight: Double = 1000.0,
    var centerWeight: Double = 3.0,
    var mobilityWeight: Double = 1.5,
    var gamesPlayed: Int = 0,
    var gamesWon: Int = 0
)

class AILearningManager(context: Context) {
    private val weightsFile = File(context.filesDir, "ai_learning_weights_v3.txt")
    private val patternsFile = File(context.filesDir, "ai_learned_patterns.txt")
    
    // Mémorisation thread-safe des tactiques du joueur (Clé de motif -> Score d'efficacité)
    private val learnedPatterns = ConcurrentHashMap<String, Double>()

    init {
        loadPatterns()
    }

    fun loadWeights(): AIWeights {
        try {
            if (weightsFile.exists()) {
                val parts = weightsFile.readText().trim().split(",")
                if (parts.size >= 6) {
                    return AIWeights(
                        captureWeight = parts[0].toDouble(),
                        defenseWeight = parts[1].toDouble(),
                        centerWeight = parts[2].toDouble(),
                        mobilityWeight = parts[3].toDouble(),
                        gamesPlayed = parts[4].toInt(),
                        gamesWon = parts[5].toInt()
                    )
                }
            }
        } catch (_: Exception) {}
        return AIWeights()
    }

    fun saveWeights(w: AIWeights) {
        try {
            weightsFile.writeText("${w.captureWeight},${w.defenseWeight},${w.centerWeight},${w.mobilityWeight},${w.gamesPlayed},${w.gamesWon}")
        } catch (_: Exception) {}
    }

    private fun loadPatterns() {
        try {
            if (patternsFile.exists()) {
                patternsFile.readLines().forEach { line ->
                    val parts = line.split("=")
                    if (parts.size == 2) {
                        learnedPatterns[parts[0]] = parts[1].toDoubleOrNull() ?: 0.0
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun savePatterns() {
        try {
            val lines = learnedPatterns.entries.map { "${it.key}=${it.value}" }
            patternsFile.writeText(lines.joinToString("\n"))
        } catch (_: Exception) {}
    }

    // L'IA mémorise le coup du joueur et analyse le contexte local autour de la case jouée
    fun memorizePlayerMove(state: GameState, move: Position, wasCapture: Boolean) {
        val patternKey = extractPatternKey(state, move)
        val currentScore = learnedPatterns[patternKey] ?: 0.0
        val bonus = if (wasCapture) 5.0 else 1.0
        learnedPatterns[patternKey] = currentScore + bonus
        savePatterns()
    }

    // Récupère le bonus appris à partir d'une clé de motif déjà extraite
    fun getLearnedBonusForKey(patternKey: String): Double {
        val score = learnedPatterns[patternKey] ?: 0.0
        return score * 300.0
    }

    // Récupère le bonus appris pour un coup donné selon l'expérience passée
    fun getLearnedMoveBonus(state: GameState, move: Position): Double {
        val patternKey = extractPatternKey(state, move)
        return getLearnedBonusForKey(patternKey)
    }

    private fun extractPatternKey(state: GameState, center: Position): String {
        val sb = StringBuilder()
        for (dx in -1..1) {
            for (dy in -1..1) {
                if (dx == 0 && dy == 0) continue
                val p = Position(center.x + dx, center.y + dy)
                val e = state.electrons.find { it.position == p && !it.isCaptured }
                val code = when {
                    e == null -> "0"
                    e.owner == Player.PLAYER1 -> "1"
                    else -> "2"
                }
                sb.append(code)
            }
        }
        return sb.toString()
    }

    fun recordResult(aiWon: Boolean) {
        val w = loadWeights()
        w.gamesPlayed++
        if (aiWon) {
            w.gamesWon++
            w.captureWeight *= 1.02
        } else {
            // En cas de défaite, l'IA ajuste ses poids pour contrer la stratégie adverse
            w.captureWeight *= 1.08
            w.defenseWeight *= 0.90
            w.centerWeight *= 1.05
        }
        saveWeights(w)
    }
}
