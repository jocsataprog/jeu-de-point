package com.example.moleculegame

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

internal fun computeCaptures(
    boardSize: Int,
    electrons: List<Electron>,
    lastMove: Position,
    player: Player
): Pair<Int, List<Electron>> {
    val simulatedElectrons = electrons.toMutableList()
    val opponent = if (player == Player.PLAYER1) Player.PLAYER2 else Player.PLAYER1
    val directions = listOf(Pair(1, 0), Pair(-1, 0), Pair(0, 1), Pair(0, -1))
    
    val minX = electrons.minOfOrNull { it.position.x } ?: 0
    val maxX = electrons.maxOfOrNull { it.position.x } ?: boardSize
    val minY = electrons.minOfOrNull { it.position.y } ?: 0
    val maxY = electrons.maxOfOrNull { it.position.y } ?: boardSize

    var totalCaptures = 0
    val totallyEnclosedVisited = mutableSetOf<Position>()
    val capturedGroups = mutableListOf<Pair<List<Electron>, List<Position>>>()

    for ((dx, dy) in directions) {
        val startPos = Position(lastMove.x + dx, lastMove.y + dy)
        if (startPos.x < 0 || startPos.x > boardSize || startPos.y < 0 || startPos.y > boardSize) continue
        if (totallyEnclosedVisited.contains(startPos)) continue
        
        val startElectron = simulatedElectrons.find { it.position == startPos && !it.isCaptured }
        if (startElectron != null && startElectron.owner == player) continue 

        val queue = ArrayDeque<Position>()
        val visited = mutableSetOf<Position>()
        val boundary = mutableSetOf<Position>()
        val enclosedOpponents = mutableListOf<Electron>()
        var escapes = false

        queue.add(startPos)
        visited.add(startPos)

        while (queue.isNotEmpty()) {
            val curr = queue.removeFirst()
            val e = simulatedElectrons.find { it.position == curr && !it.isCaptured }
            if (e != null && e.owner == opponent) {
                enclosedOpponents.add(e)
            }

            for ((ndx, ndy) in directions) {
                val nPos = Position(curr.x + ndx, curr.y + ndy)
                
                if (nPos.x < 0 || nPos.x > boardSize || nPos.y < 0 || nPos.y > boardSize) {
                    escapes = true
                } else if (nPos.x < minX || nPos.x > maxX || nPos.y < minY || nPos.y > maxY) {
                    escapes = true
                } else if (!visited.contains(nPos)) {
                    val nElectron = simulatedElectrons.find { it.position == nPos && !it.isCaptured }
                    if (nElectron != null && nElectron.owner == player) {
                        boundary.add(nPos)
                    } else {
                        visited.add(nPos)
                        queue.add(nPos)
                    }
                }
            }
            if (escapes) break
        }

        // RÈGLE : Si la zone encerclée contient au moins un électron de la MÊME couleur (joueur captureur), la capture est impossible !
        val hasSameColorInside = simulatedElectrons.any { e ->
            !e.isCaptured && e.owner == player && e.position in visited && e.position !in boundary
        }

        if (!escapes && !hasSameColorInside) {
            totallyEnclosedVisited.addAll(visited)
            if (enclosedOpponents.isNotEmpty()) {
                boundary.add(lastMove) 
                capturedGroups.add(Pair(enclosedOpponents, boundary.toList()))
                totalCaptures += enclosedOpponents.size
            }
        }
    }

    for ((group, boundary) in capturedGroups) {
        for (e in group) {
            val idx = simulatedElectrons.indexOf(e)
            simulatedElectrons[idx] = e.copy(isCaptured = true, capturerPolygon = boundary)
        }
    }

    return Pair(totalCaptures, simulatedElectrons)
}

internal fun checkPlacedInOpponentEnclosure(
    boardSize: Int,
    electrons: List<Electron>,
    placedElectron: Electron
): Pair<Boolean, List<Position>> {
    val player = placedElectron.owner
    val opponent = if (player == Player.PLAYER1) Player.PLAYER2 else Player.PLAYER1
    val startPos = placedElectron.position

    val minX = electrons.minOfOrNull { it.position.x } ?: 0
    val maxX = electrons.maxOfOrNull { it.position.x } ?: boardSize
    val minY = electrons.minOfOrNull { it.position.y } ?: 0
    val maxY = electrons.maxOfOrNull { it.position.y } ?: boardSize

    val directions = listOf(Pair(1, 0), Pair(-1, 0), Pair(0, 1), Pair(0, -1))
    val queue = ArrayDeque<Position>()
    val visited = mutableSetOf<Position>()
    val boundary = mutableSetOf<Position>()
    var escapes = false

    queue.add(startPos)
    visited.add(startPos)

    while (queue.isNotEmpty()) {
        val curr = queue.removeFirst()

        for ((ndx, ndy) in directions) {
            val nPos = Position(curr.x + ndx, curr.y + ndy)

            if (nPos.x < 0 || nPos.x > boardSize || nPos.y < 0 || nPos.y > boardSize) {
                escapes = true
            } else if (nPos.x < minX || nPos.x > maxX || nPos.y < minY || nPos.y > maxY) {
                escapes = true
            } else if (!visited.contains(nPos)) {
                val nElectron = electrons.find { it.position == nPos && !it.isCaptured }
                if (nElectron != null && nElectron.owner == opponent) {
                    boundary.add(nPos)
                } else {
                    visited.add(nPos)
                    queue.add(nPos)
                }
            }
        }
        if (escapes) break
    }

    if (!escapes) {
        val hasOpponentInside = electrons.any { e ->
            !e.isCaptured && e.owner == opponent && e.position in visited && e.position !in boundary
        }
        if (!hasOpponentInside) {
            return Pair(true, boundary.toList())
        }
    }

    return Pair(false, emptyList())
}

internal fun hasLiberties(boardSize: Int, electrons: List<Electron>, startPos: Position, player: Player): Boolean {
    val minX = electrons.minOfOrNull { it.position.x } ?: 0
    val maxX = electrons.maxOfOrNull { it.position.x } ?: boardSize
    val minY = electrons.minOfOrNull { it.position.y } ?: 0
    val maxY = electrons.maxOfOrNull { it.position.y } ?: boardSize

    val queue = ArrayDeque<Position>()
    val visited = mutableSetOf<Position>()
    val directions = listOf(Pair(1, 0), Pair(-1, 0), Pair(0, 1), Pair(0, -1))
    
    queue.add(startPos)
    visited.add(startPos)
    
    while(queue.isNotEmpty()) {
        val curr = queue.removeFirst()
        for ((dx, dy) in directions) {
            val nPos = Position(curr.x + dx, curr.y + dy)
            if (nPos.x < 0 || nPos.x > boardSize || nPos.y < 0 || nPos.y > boardSize) return true
            if (nPos.x < minX || nPos.x > maxX || nPos.y < minY || nPos.y > maxY) return true
            
            if (!visited.contains(nPos)) {
                val nElectron = electrons.find { it.position == nPos && !it.isCaptured }
                if (nElectron == null) {
                    return true // On a trouvé une liberté !
                } else if (nElectron.owner == player) {
                    visited.add(nPos)
                    queue.add(nPos)
                }
            }
        }
    }
    return false
}

internal fun reviveElectrons(boardSize: Int, electrons: List<Electron>, scores: MutableMap<Player, Int>): List<Electron> {
    // RÈGLE : Une fois un territoire encerclé, il le reste jusqu'à la fin du jeu.
    // Quand l'adversaire entoure un territoire déjà encerclé, les traits d'encerclement intérieurs sont conservés de façon permanente.
    return electrons
}

internal fun getStraightLinePenalty(positions: Set<Position>, move: Position): Double {
    val directions = listOf(
        Pair(1, 0),  // Horizontale
        Pair(0, 1),  // Verticale
        Pair(1, 1),  // Diagonale \
        Pair(1, -1)  // Diagonale /
    )
    var totalPenalty = 0.0
    for ((dx, dy) in directions) {
        var count1 = 0
        while (positions.contains(Position(move.x + (count1 + 1) * dx, move.y + (count1 + 1) * dy))) {
            count1++
        }
        var count2 = 0
        while (positions.contains(Position(move.x - (count2 + 1) * dx, move.y - (count2 + 1) * dy))) {
            count2++
        }
        val lineLength = count1 + 1 + count2
        if (lineLength >= 3) {
            totalPenalty += (lineLength - 2) * 800.0 // Pénalité pour alignement en ligne droite de 3+ pions
        }
    }
    return totalPenalty
}

internal fun recalculateScores(electrons: List<Electron>): Map<Player, Int> {
    var p1Score = 0
    var p2Score = 0

    for (e in electrons) {
        if (e.isCaptured && e.capturerPolygon != null) {
            val boundaryPosSet = e.capturerPolygon!!.toSet()
            val boundaryElectrons = electrons.filter { it.position in boundaryPosSet }
            
            // Un encerclement ne rapporte de points au captureur que si ses propres lignes/pions de capture ne sont pas eux-mêmes capturés
            val isBoundaryCaptured = boundaryElectrons.isNotEmpty() && boundaryElectrons.all { it.isCaptured }
            
            if (!isBoundaryCaptured) {
                val capturerOwner = boundaryElectrons.firstOrNull()?.owner
                    ?: (if (e.owner == Player.PLAYER1) Player.PLAYER2 else Player.PLAYER1)
                
                if (capturerOwner == Player.PLAYER1) {
                    p1Score += 1
                } else {
                    p2Score += 1
                }
            }
        }
    }

    return mapOf(Player.PLAYER1 to p1Score, Player.PLAYER2 to p2Score)
}

class GameEngine(private val initialLevel: Int = 1, private val initialBoardSize: Int = 50) {
    private val _gameState = MutableStateFlow(generateLevel(initialLevel, initialBoardSize))
    val gameState: StateFlow<GameState> = _gameState.asStateFlow()

    fun resetGame(level: Int, boardSize: Int) {
        _gameState.value = generateLevel(level, boardSize)
    }

    fun placeElectron(position: Position) {
        _gameState.update { currentState ->
            if (currentState.electrons.any { it.position == position }) {
                return@update currentState
            }
            if (position.x < 0 || position.x > currentState.boardSize || position.y < 0 || position.y > currentState.boardSize) {
                return@update currentState
            }

            val currentPlayer = currentState.currentPlayer
            val newElectron = Electron(
                id = UUID.randomUUID().toString(),
                owner = currentPlayer,
                position = position
            )

            // 1. Calcul des captures directes
            var (captures, newElectrons) = computeCaptures(
                boardSize = currentState.boardSize,
                electrons = currentState.electrons + newElectron,
                lastMove = position,
                player = currentPlayer
            )

            if (captures == 0) {
                // RÈGLE : Si le joueur pose un électron dans un champ DÉJÀ encerclé par l'adversaire
                val placedElectronInList = newElectrons.find { it.id == newElectron.id } ?: newElectron
                if (!placedElectronInList.isCaptured) {
                    val (isInOpponentTerritory, oppBoundary) = checkPlacedInOpponentEnclosure(
                        boardSize = currentState.boardSize,
                        electrons = newElectrons,
                        placedElectron = placedElectronInList
                    )
                    if (isInOpponentTerritory) {
                        newElectrons = newElectrons.map { el ->
                            if (el.id == newElectron.id) {
                                el.copy(isCaptured = true, capturerPolygon = oppBoundary)
                            } else {
                                el
                            }
                        }
                    }
                }
            }
            
            val finalElectrons = reviveElectrons(currentState.boardSize, newElectrons, mutableMapOf())
            
            // Recalcul exact des scores selon la règle des captures et contre-captures
            val scoresMap = recalculateScores(finalElectrons)

            val nextPlayer = if (currentPlayer == Player.PLAYER1) Player.PLAYER2 else Player.PLAYER1

            currentState.copy(
                electrons = finalElectrons,
                currentPlayer = nextPlayer,
                scores = scoresMap
            )
        }
    }

    private fun generateLevel(level: Int, boardSize: Int): GameState {
        return GameState(
            boardSize = boardSize,
            atoms = emptyList(),
            electrons = emptyList(),
            currentPlayer = Player.PLAYER1,
            scores = mapOf(Player.PLAYER1 to 0, Player.PLAYER2 to 0),
            level = level
        )
    }
}

