package com.example.moleculegame

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GameViewModel(application: Application) : AndroidViewModel(application) {
    val learningManager = AILearningManager(application)
    private val engine = GameEngine(initialLevel = 1, initialBoardSize = 50)
    val gameState: StateFlow<GameState> = engine.gameState

    private val _isAIThinking = MutableStateFlow(false)
    val isAIThinking: StateFlow<Boolean> = _isAIThinking.asStateFlow()

    private var aiEngine = AIEngine(
        difficultyConfig = AIDifficulty.fromLevel(1),
        weights = learningManager.loadWeights(),
        learningManager = learningManager
    )
    private var aiJob: Job? = null

    fun resetGame(level: Int, boardSize: Int) {
        aiJob?.cancel()
        _isAIThinking.value = false

        val currentScores = gameState.value.scores
        val p1Score = currentScores[Player.PLAYER1] ?: 0
        val p2Score = currentScores[Player.PLAYER2] ?: 0

        engine.resetGame(level, boardSize)
        val difficulty = AIDifficulty.fromLevel(level)
        aiEngine = AIEngine(
            difficultyConfig = difficulty,
            weights = AIWeights(),
            learningManager = learningManager
        )

        viewModelScope.launch {
            val updatedWeights = withContext(Dispatchers.IO) {
                if (p1Score > 0 || p2Score > 0) {
                    val aiWon = p2Score >= p1Score
                    learningManager.recordResult(aiWon)
                }
                learningManager.loadWeights()
            }
            if (gameState.value.level == level) {
                aiEngine = AIEngine(
                    difficultyConfig = difficulty,
                    weights = updatedWeights,
                    learningManager = learningManager
                )
            }
        }
    }

    fun getLearningStats(): String {
        val w = learningManager.loadWeights()
        val winRate = if (w.gamesPlayed > 0) (w.gamesWon * 100) / w.gamesPlayed else 0
        return "🧠 Expérience IA : ${w.gamesPlayed} parties | Victoires : $winRate%"
    }

    fun onCellClicked(position: Position) {
        if (_isAIThinking.value) return

        val currentState = gameState.value
        if (currentState.currentPlayer == Player.PLAYER1) {
            val oldP1Score = currentState.scores[Player.PLAYER1] ?: 0
            val oldCount = currentState.electrons.size

            engine.placeElectron(position)

            val newState = engine.gameState.value
            if (newState.electrons.size == oldCount) return

            val newP1Score = newState.scores[Player.PLAYER1] ?: 0
            val wasCapture = newP1Score > oldP1Score

            // Mémorisation hors thread UI
            viewModelScope.launch(Dispatchers.IO) {
                learningManager.memorizePlayerMove(currentState, position, wasCapture)
            }

            if (newState.currentPlayer == Player.PLAYER2) {
                playAITurn()
            }
        }
    }

    private fun playAITurn() {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _isAIThinking.value = true
            try {
                delay(80)
                val snapshot = engine.gameState.value
                if (snapshot.currentPlayer != Player.PLAYER2) return@launch

                val aiMove = withContext(Dispatchers.Default) {
                    aiEngine.calculateBestMove(snapshot, isCancelled = { !isActive })
                }

                if (isActive && aiMove != null && engine.gameState.value.currentPlayer == Player.PLAYER2) {
                    engine.placeElectron(aiMove)
                }
            } finally {
                _isAIThinking.value = false
            }
        }
    }
}
