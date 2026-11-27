package com.example.moleculegame

import kotlin.math.abs
import kotlin.random.Random

enum class AIDifficulty(
    val level: Int,
    val label: String,
    val maxDepth: Int,
    val timeLimitMs: Long,
    val branchLimit: Int,
    val searchRadius: Int,
    val randomNoise: Double,
    val blunderChancePercent: Int
) {
    FACILE(
        level = 1,
        label = "Facile",
        maxDepth = 2,
        timeLimitMs = 200L,
        branchLimit = 8,
        searchRadius = 1,
        randomNoise = 1200.0,
        blunderChancePercent = 25
    ),
    MOYEN(
        level = 2,
        label = "Moyen",
        maxDepth = 4,
        timeLimitMs = 450L,
        branchLimit = 12,
        searchRadius = 2,
        randomNoise = 40.0,
        blunderChancePercent = 0
    ),
    DIFFICILE(
        level = 3,
        label = "Difficile",
        maxDepth = 6,
        timeLimitMs = 800L,
        branchLimit = 16,
        searchRadius = 2,
        randomNoise = 0.0,
        blunderChancePercent = 0
    );

    companion object {
        fun fromLevel(level: Int): AIDifficulty = when (level) {
            1 -> FACILE
            2 -> MOYEN
            else -> DIFFICILE
        }
    }
}

/**
 * Représentation compacte et mutable du plateau dédiée à la recherche Minimax.
 * Utilise des tableaux primitifs réutilisables avec make/unmake sans cloner GameState.
 */
internal class SearchBoard(boardSize: Int) {
    companion object {
        const val EMPTY: Byte = 0
        const val P1_FREE: Byte = 1
        const val P2_FREE: Byte = 2
        const val P1_CAPTURED: Byte = -1
        const val P2_CAPTURED: Byte = -2

        private val DX4 = intArrayOf(1, -1, 0, 0)
        private val DY4 = intArrayOf(0, 0, 1, -1)

        fun playerCode(player: Player): Byte =
            if (player == Player.PLAYER1) P1_FREE else P2_FREE

        fun opponentCode(code: Byte): Byte =
            if (code == P1_FREE) P2_FREE else P1_FREE

        fun capturedCode(code: Byte): Byte =
            (-code).toByte()

        private fun cellHash(idx: Int, cell: Byte): Long {
            if (cell == EMPTY) return 0L
            var z = (idx.toLong() + 1L) * 0x9E3779B97F4A7C15UL.toLong() +
                cell.toLong() * 0xBF58476D1CE4E5B9UL.toLong()
            z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
            z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
            return z xor (z ushr 31)
        }
    }

    var boardSize: Int = boardSize
        private set
    var stride: Int = boardSize + 1
        private set
    private var totalCells: Int = stride * stride

    var grid: ByteArray = ByteArray(totalCells)
        private set
    private var bfsStamp: IntArray = IntArray(totalCells)
    private var phaseStamp: IntArray = IntArray(totalCells)
    private var bfsQueue: IntArray = IntArray(minOf(totalCells, 65536))

    private var bfsCounter = 1
    private var phaseCounter = 1

    var minX = 0
    var maxX = 0
    var minY = 0
    var maxY = 0

    var p1Score = 0
    var p2Score = 0
    var zobristHash: Long = 0L

    var pieceCoords: IntArray = IntArray(256)
        private set
    var pieceCount: Int = 0
        private set

    // Pile d'annulation pré-allouée par profondeur pour make/unmake sans allocation
    private val maxUndoDepth = 32
    private val undoMoveIdx = IntArray(maxUndoDepth)
    private val undoMover = ByteArray(maxUndoDepth)
    private val undoMinX = IntArray(maxUndoDepth)
    private val undoMaxX = IntArray(maxUndoDepth)
    private val undoMinY = IntArray(maxUndoDepth)
    private val undoMaxY = IntArray(maxUndoDepth)
    private val undoP1Score = IntArray(maxUndoDepth)
    private val undoP2Score = IntArray(maxUndoDepth)
    private val undoHash = LongArray(maxUndoDepth)
    private val undoCapturedList = Array(maxUndoDepth) { IntArray(64) }
    private val undoCapturedCount = IntArray(maxUndoDepth)

    private var tempOppBuffer = IntArray(128)
    private val tempLayerCurr = IntArray(64)
    private val tempLayerNext = IntArray(64)

    fun resetFrom(state: GameState) {
        val neededSize = state.boardSize
        val neededStride = neededSize + 1
        val neededTotal = neededStride * neededStride
        if (neededTotal > grid.size) {
            grid = ByteArray(neededTotal)
            bfsStamp = IntArray(neededTotal)
            phaseStamp = IntArray(neededTotal)
            bfsQueue = IntArray(minOf(neededTotal, 65536))
        } else {
            grid.fill(EMPTY, 0, neededTotal)
        }
        boardSize = neededSize
        stride = neededStride
        totalCells = neededTotal

        pieceCount = 0
        zobristHash = 0L
        p1Score = state.scores[Player.PLAYER1] ?: 0
        p2Score = state.scores[Player.PLAYER2] ?: 0

        if (state.electrons.isEmpty()) {
            minX = 0
            maxX = boardSize
            minY = 0
            maxY = boardSize
            return
        }

        minX = Int.MAX_VALUE
        maxX = Int.MIN_VALUE
        minY = Int.MAX_VALUE
        maxY = Int.MIN_VALUE

        for (e in state.electrons) {
            val x = e.position.x
            val y = e.position.y
            if (x !in 0..boardSize || y !in 0..boardSize) continue
            val idx = y * stride + x
            val code = when {
                !e.isCaptured && e.owner == Player.PLAYER1 -> P1_FREE
                !e.isCaptured && e.owner == Player.PLAYER2 -> P2_FREE
                e.isCaptured && e.owner == Player.PLAYER1 -> P1_CAPTURED
                else -> P2_CAPTURED
            }
            grid[idx] = code
            zobristHash = zobristHash xor cellHash(idx, code)
            addPieceCoord(idx)

            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
    }

    private fun addPieceCoord(idx: Int) {
        if (pieceCount >= pieceCoords.size) {
            pieceCoords = pieceCoords.copyOf(pieceCoords.size * 2)
        }
        pieceCoords[pieceCount++] = idx
    }

    private fun nextBfsMark(): Int {
        bfsCounter++
        if (bfsCounter >= Int.MAX_VALUE - 4) {
            bfsStamp.fill(0, 0, totalCells)
            bfsCounter = 1
        }
        return bfsCounter
    }

    private fun nextPhaseMark(): Int {
        phaseCounter++
        if (phaseCounter >= Int.MAX_VALUE - 4) {
            phaseStamp.fill(0, 0, totalCells)
            phaseCounter = 1
        }
        return phaseCounter
    }

    private fun ensureQueueCapacity(needed: Int) {
        if (needed >= bfsQueue.size) {
            bfsQueue = bfsQueue.copyOf(minOf(totalCells, bfsQueue.size * 2))
        }
    }

    /**
     * Simule un coup en place sans cloner le plateau.
     * Retourne false si le coup est illégal ou suicidaire (dans une enclave sans capture).
     */
    fun makeMove(idx: Int, mover: Byte, depth: Int): Boolean {
        if (grid[idx] != EMPTY) return false
        val x = idx % stride
        val y = idx / stride

        undoMoveIdx[depth] = idx
        undoMover[depth] = mover
        undoMinX[depth] = minX
        undoMaxX[depth] = maxX
        undoMinY[depth] = minY
        undoMaxY[depth] = maxY
        undoP1Score[depth] = p1Score
        undoP2Score[depth] = p2Score
        undoHash[depth] = zobristHash
        undoCapturedCount[depth] = 0

        grid[idx] = mover
        zobristHash = zobristHash xor cellHash(idx, mover)
        addPieceCoord(idx)

        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y

        val opp = opponentCode(mover)
        val oppCap = capturedCode(opp)
        val enclosedMark = nextPhaseMark()

        var capTotal = 0

        for (d in 0 until 4) {
            val sx = x + DX4[d]
            val sy = y + DY4[d]
            if (sx < 0 || sx > boardSize || sy < 0 || sy > boardSize) continue
            val startIdx = sy * stride + sx
            if (phaseStamp[startIdx] == enclosedMark) continue
            if (grid[startIdx] == mover) continue

            val visitMark = nextBfsMark()
            var qHead = 0
            var qTail = 0
            bfsQueue[qTail++] = startIdx
            bfsStamp[startIdx] = visitMark

            var escapes = false
            var oppCount = 0

            while (qHead < qTail) {
                val curr = bfsQueue[qHead++]
                if (grid[curr] == opp) {
                    if (oppCount >= tempOppBuffer.size) {
                        tempOppBuffer = tempOppBuffer.copyOf(tempOppBuffer.size * 2)
                    }
                    tempOppBuffer[oppCount++] = curr
                }

                val cx = curr % stride
                val cy = curr / stride

                for (nd in 0 until 4) {
                    val nx = cx + DX4[nd]
                    val ny = cy + DY4[nd]
                    if (nx < 0 || nx > boardSize || ny < 0 || ny > boardSize ||
                        nx < minX || nx > maxX || ny < minY || ny > maxY
                    ) {
                        escapes = true
                        break
                    }
                    val nIdx = ny * stride + nx
                    if (grid[nIdx] != mover && bfsStamp[nIdx] != visitMark) {
                        bfsStamp[nIdx] = visitMark
                        ensureQueueCapacity(qTail + 1)
                        bfsQueue[qTail++] = nIdx
                    }
                }
                if (escapes) break
            }

            if (!escapes) {
                for (k in 0 until qTail) {
                    phaseStamp[bfsQueue[k]] = enclosedMark
                }
                if (oppCount > 0) {
                    var arr = undoCapturedList[depth]
                    if (capTotal + oppCount > arr.size) {
                        arr = arr.copyOf(maxOf(arr.size * 2, capTotal + oppCount))
                        undoCapturedList[depth] = arr
                    }
                    for (k in 0 until oppCount) {
                        arr[capTotal++] = tempOppBuffer[k]
                    }
                }
            }
        }

        if (capTotal > 0) {
            val arr = undoCapturedList[depth]
            for (k in 0 until capTotal) {
                val cIdx = arr[k]
                grid[cIdx] = oppCap
                zobristHash = zobristHash xor cellHash(cIdx, opp) xor cellHash(cIdx, oppCap)
            }
            undoCapturedCount[depth] = capTotal
            if (mover == P1_FREE) p1Score += capTotal else p2Score += capTotal
            return true
        }

        // Sans capture : vérifier qu'on ne joue pas dans une enclave adverse/fermée (suicide)
        if (!hasEscapeOrLiberty(idx, mover, opp)) {
            unmakeMove(depth)
            return false
        }

        return true
    }

    fun unmakeMove(depth: Int) {
        val idx = undoMoveIdx[depth]
        val capCount = undoCapturedCount[depth]
        if (capCount > 0) {
            val opp = opponentCode(undoMover[depth])
            val arr = undoCapturedList[depth]
            for (k in 0 until capCount) {
                grid[arr[k]] = opp
            }
        }
        grid[idx] = EMPTY
        pieceCount--
        minX = undoMinX[depth]
        maxX = undoMaxX[depth]
        minY = undoMinY[depth]
        maxY = undoMaxY[depth]
        p1Score = undoP1Score[depth]
        p2Score = undoP2Score[depth]
        zobristHash = undoHash[depth]
    }

    /**
     * Vérifie que le pion placé a une voie de fuite hors des enclaves adverses ET une liberté.
     * Cohérent avec checkPlacedInOpponentEnclosure + hasLiberties de GameEngine.kt.
     */
    private fun hasEscapeOrLiberty(startIdx: Int, mover: Byte, opp: Byte): Boolean {
        // 1. Vérifier s'il existe au moins une liberté (case non occupée par un pion libre)
        val visitMark = nextBfsMark()
        var qHead = 0
        var qTail = 0
        bfsQueue[qTail++] = startIdx
        bfsStamp[startIdx] = visitMark
        var foundEmptyOrEdge = false

        while (qHead < qTail) {
            val curr = bfsQueue[qHead++]
            val cx = curr % stride
            val cy = curr / stride
            for (d in 0 until 4) {
                val nx = cx + DX4[d]
                val ny = cy + DY4[d]
                if (nx < 0 || nx > boardSize || ny < 0 || ny > boardSize ||
                    nx < minX || nx > maxX || ny < minY || ny > maxY
                ) {
                    foundEmptyOrEdge = true
                    break
                }
                val nIdx = ny * stride + nx
                val cell = grid[nIdx]
                if (cell <= 0) {
                    foundEmptyOrEdge = true
                    break
                } else if (cell == mover && bfsStamp[nIdx] != visitMark) {
                    bfsStamp[nIdx] = visitMark
                    ensureQueueCapacity(qTail + 1)
                    bfsQueue[qTail++] = nIdx
                }
            }
            if (foundEmptyOrEdge) break
        }
        if (!foundEmptyOrEdge) return false

        // 2. Vérifier que le pion n'est pas placé à l'intérieur d'une boucle fermée de l'adversaire
        val encMark = nextBfsMark()
        qHead = 0
        qTail = 0
        bfsQueue[qTail++] = startIdx
        bfsStamp[startIdx] = encMark

        while (qHead < qTail) {
            val curr = bfsQueue[qHead++]
            val cx = curr % stride
            val cy = curr / stride
            for (d in 0 until 4) {
                val nx = cx + DX4[d]
                val ny = cy + DY4[d]
                if (nx < 0 || nx > boardSize || ny < 0 || ny > boardSize ||
                    nx < minX || nx > maxX || ny < minY || ny > maxY
                ) {
                    return true // S'échappe vers l'extérieur
                }
                val nIdx = ny * stride + nx
                if (grid[nIdx] != opp && bfsStamp[nIdx] != encMark) {
                    bfsStamp[nIdx] = encMark
                    ensureQueueCapacity(qTail + 1)
                    bfsQueue[qTail++] = nIdx
                }
            }
        }
        return false
    }

    /**
     * Génère les cases vides candidates dans un rayon de 1 à maxRadius autour des pions actifs.
     * Les coups à distance 1 sont placés avant les coups à distance 2.
     */
    fun generateCandidates(maxRadius: Int, outIndices: IntArray, outIsRadius1: BooleanArray): Int {
        val mark = nextPhaseMark()
        var count = 0
        val cap = outIndices.size

        // Passe 1 : Rayon 1 (8 directions autour des pions libres)
        for (i in 0 until pieceCount) {
            val pIdx = pieceCoords[i]
            if (grid[pIdx] <= 0) continue
            val px = pIdx % stride
            val py = pIdx / stride

            for (dx in -1..1) {
                val nx = px + dx
                if (nx < 0 || nx > boardSize) continue
                for (dy in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val ny = py + dy
                    if (ny < 0 || ny > boardSize) continue
                    val nIdx = ny * stride + nx
                    if (grid[nIdx] == EMPTY && phaseStamp[nIdx] != mark) {
                        phaseStamp[nIdx] = mark
                        if (count < cap) {
                            outIndices[count] = nIdx
                            outIsRadius1[count] = true
                            count++
                        }
                    }
                }
            }
        }

        // Passe 2 : Rayon 2 (anneau externe à distance Chebyshev == 2)
        if (maxRadius >= 2 && count < cap) {
            for (i in 0 until pieceCount) {
                val pIdx = pieceCoords[i]
                if (grid[pIdx] <= 0) continue
                val px = pIdx % stride
                val py = pIdx / stride

                for (dx in -2..2) {
                    val nx = px + dx
                    if (nx < 0 || nx > boardSize) continue
                    for (dy in -2..2) {
                        if (abs(dx) <= 1 && abs(dy) <= 1) continue
                        val ny = py + dy
                        if (ny < 0 || ny > boardSize) continue
                        val nIdx = ny * stride + nx
                        if (grid[nIdx] == EMPTY && phaseStamp[nIdx] != mark) {
                            phaseStamp[nIdx] = mark
                            if (count < cap) {
                                outIndices[count] = nIdx
                                outIsRadius1[count] = false
                                count++
                            }
                        }
                    }
                }
            }
        }

        return count
    }

    /**
     * Analyse tactique complète par BFS (libertés / voies de fuite par largeur de couche),
     * chaînes diagonales d'encerclement et menaces doubles (fourchettes).
     */
    fun evaluate(aiCode: Byte, isAiTurnNext: Boolean, weights: AIWeights): Double {
        val oppCode = opponentCode(aiCode)
        val aiScore = if (aiCode == P1_FREE) p1Score else p2Score
        val oppScore = if (oppCode == P1_FREE) p1Score else p2Score

        val capMult = (weights.captureWeight / 15000.0).coerceIn(0.8, 2.0)
        val defMult = (weights.defenseWeight / 1000.0).coerceIn(0.85, 1.8)
        val ctrMult = (weights.centerWeight / 3.0).coerceIn(0.5, 2.0)

        var score = (aiScore - oppScore) * 20000.0 * capMult

        val visitedGroupMark = nextPhaseMark()
        var aiThreatenedGroups = 0
        var oppThreatenedGroups = 0

        var sumX = 0
        var sumY = 0
        var activeTotal = 0
        for (i in 0 until pieceCount) {
            val pIdx = pieceCoords[i]
            if (grid[pIdx] > 0) {
                sumX += pIdx % stride
                sumY += pIdx / stride
                activeTotal++
            }
        }
        val centerX = if (activeTotal > 0) sumX.toDouble() / activeTotal else boardSize / 2.0
        val centerY = if (activeTotal > 0) sumY.toDouble() / activeTotal else boardSize / 2.0

        var diagonalChainBonus = 0.0
        var structureBonus = 0.0
        var linePenalty = 0.0
        var localCenterBonus = 0.0

        for (i in 0 until pieceCount) {
            val pIdx = pieceCoords[i]
            val cell = grid[pIdx]
            if (cell <= 0) continue

            val px = pIdx % stride
            val py = pIdx / stride

            // 1. Analyse des libertés et voies de fuite du groupe via BFS en couches
            if (phaseStamp[pIdx] != visitedGroupMark) {
                val (groupSize, minLayerWidth) = analyzeGroupEscapeWidth(
                    startIdx = pIdx,
                    owner = cell,
                    opp = oppCode,
                    aiCode = aiCode,
                    groupMark = visitedGroupMark
                )

                val isAiGroup = (cell == aiCode)
                if (minLayerWidth == 1) {
                    val urgency = if (isAiGroup) {
                        if (isAiTurnNext) 1.0 else 1.5
                    } else {
                        if (isAiTurnNext) 1.4 else 0.9
                    }
                    val valPts = (groupSize * 4500.0 + 3000.0) * urgency
                    if (isAiGroup) {
                        score -= valPts * defMult
                        aiThreatenedGroups++
                    } else {
                        score += valPts
                        oppThreatenedGroups++
                    }
                } else if (minLayerWidth == 2) {
                    val valPts = groupSize * 1400.0 + 900.0
                    if (isAiGroup) {
                        score -= valPts * defMult
                        aiThreatenedGroups++
                    } else {
                        score += valPts
                        oppThreatenedGroups++
                    }
                } else if (minLayerWidth == 3) {
                    val valPts = groupSize * 350.0
                    if (isAiGroup) score -= valPts else score += valPts
                }
            }

            // 2. Chaînes diagonales d'encerclement, virages et contrôle local pour les pions IA
            if (cell == aiCode) {
                val hasEnemyNearby = hasEnemyInRadius2(px, py, oppCode)
                if (hasEnemyNearby) {
                    // Compter chaque lien diagonal vers droite (+1, +1) et (+1, -1) pour éviter le double comptage
                    if (px + 1 <= boardSize) {
                        if (py + 1 <= boardSize && grid[(py + 1) * stride + (px + 1)] == aiCode) {
                            diagonalChainBonus += 240.0
                        }
                        if (py - 1 >= 0 && grid[(py - 1) * stride + (px + 1)] == aiCode) {
                            diagonalChainBonus += 240.0
                        }
                    }
                }

                // Bonus d'angle / virage pour favoriser la fermeture des boucles
                val hasN = py > 0 && grid[(py - 1) * stride + px] == aiCode
                val hasS = py < boardSize && grid[(py + 1) * stride + px] == aiCode
                val hasW = px > 0 && grid[py * stride + (px - 1)] == aiCode
                val hasE = px < boardSize && grid[py * stride + (px + 1)] == aiCode
                if ((hasN || hasS) && (hasE || hasW)) {
                    structureBonus += 130.0
                }

                // Légère pénalité sur les alignements stériles de 3+ sans contact ennemi
                if (!hasEnemyNearby) {
                    if (px + 2 <= boardSize &&
                        grid[py * stride + (px + 1)] == aiCode &&
                        grid[py * stride + (px + 2)] == aiCode
                    ) linePenalty += 120.0
                    if (py + 2 <= boardSize &&
                        grid[(py + 1) * stride + px] == aiCode &&
                        grid[(py + 2) * stride + px] == aiCode
                    ) linePenalty += 120.0
                }

                val distToBattle = abs(px - centerX) + abs(py - centerY)
                localCenterBonus += maxOf(0.0, 20.0 - distToBattle) * 3.0 * ctrMult
            }
        }

        // 3. Menaces doubles (Fourchettes)
        if (oppThreatenedGroups >= 2) {
            score += (oppThreatenedGroups - 1) * 2800.0
        }
        if (aiThreatenedGroups >= 2) {
            score -= (aiThreatenedGroups - 1) * 3400.0 * defMult
        }

        score += diagonalChainBonus + structureBonus + localCenterBonus - linePenalty
        return score
    }

    /**
     * Mesure la largeur minimale des voies de fuite (couches BFS 1..3) d'un groupe connexe.
     * Retourne Pair(tailleDuGroupe, largeurMinDeFuite).
     */
    private fun analyzeGroupEscapeWidth(
        startIdx: Int,
        owner: Byte,
        opp: Byte,
        aiCode: Byte,
        groupMark: Int
    ): Pair<Int, Int> {
        val enemy = if (owner == aiCode) opp else aiCode
        val bfsMark = nextBfsMark()

        // Étape 1 : Flood Fill du groupe connexe de même couleur
        var gHead = 0
        var gTail = 0
        bfsQueue[gTail++] = startIdx
        phaseStamp[startIdx] = groupMark
        bfsStamp[startIdx] = bfsMark

        while (gHead < gTail) {
            val curr = bfsQueue[gHead++]
            val cx = curr % stride
            val cy = curr / stride
            for (d in 0 until 4) {
                val nx = cx + DX4[d]
                val ny = cy + DY4[d]
                if (nx !in 0..boardSize || ny !in 0..boardSize) continue
                val nIdx = ny * stride + nx
                if (grid[nIdx] == owner && phaseStamp[nIdx] != groupMark) {
                    phaseStamp[nIdx] = groupMark
                    bfsStamp[nIdx] = bfsMark
                    if (gTail < 64) {
                        bfsQueue[gTail++] = nIdx
                    }
                }
            }
        }

        val groupSize = gTail

        // Étape 2 : Expansion en couches BFS (1..3) sur les cases libres pour repérer les goulets
        var currCount = 0
        for (k in 0 until groupSize) {
            if (currCount < tempLayerCurr.size) {
                tempLayerCurr[currCount++] = bfsQueue[k]
            }
        }

        var minWidth = Int.MAX_VALUE
        var totalEmptyVisited = 0

        var layer = 0
        while (layer < 3) {
            layer++
            var nextCount = 0
            var edgeBonus = 0

            for (i in 0 until currCount) {
                val curr = tempLayerCurr[i]
                val cx = curr % stride
                val cy = curr / stride

                for (d in 0 until 4) {
                    val nx = cx + DX4[d]
                    val ny = cy + DY4[d]
                    if (nx < 0 || nx > boardSize || ny < 0 || ny > boardSize) {
                        edgeBonus += 2
                        continue
                    }
                    val nIdx = ny * stride + nx
                    if (grid[nIdx] != enemy && bfsStamp[nIdx] != bfsMark) {
                        bfsStamp[nIdx] = bfsMark
                        if (nextCount < tempLayerNext.size) {
                            tempLayerNext[nextCount++] = nIdx
                        }
                        totalEmptyVisited++
                    }
                }
            }

            val layerWidth = nextCount + edgeBonus
            if (layerWidth < minWidth) {
                minWidth = layerWidth
            }

            // Si le groupe respire très largement (>= 24 cases vides sans étranglement), inutile de continuer
            if (totalEmptyVisited >= 24 && minWidth >= 4) {
                return Pair(groupSize, 4)
            }
            if (nextCount == 0) {
                return Pair(groupSize, minWidth)
            }

            for (i in 0 until nextCount) {
                tempLayerCurr[i] = tempLayerNext[i]
            }
            currCount = nextCount
        }

        return Pair(groupSize, minWidth)
    }

    private fun hasEnemyInRadius2(px: Int, py: Int, targetCode: Byte): Boolean {
        val xStart = maxOf(0, px - 2)
        val xEnd = minOf(boardSize, px + 2)
        val yStart = maxOf(0, py - 2)
        val yEnd = minOf(boardSize, py + 2)
        for (y in yStart..yEnd) {
            val rowOffset = y * stride
            for (x in xStart..xEnd) {
                if (grid[rowOffset + x] == targetCode) return true
            }
        }
        return false
    }

    /**
     * Extrait une clé locale 3x3 pour AILearningManager sans allouer de Position.
     */
    fun extractPatternKeyAt(idx: Int): String {
        val cx = idx % stride
        val cy = idx / stride
        val sb = StringBuilder(8)
        for (dx in -1..1) {
            for (dy in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = cx + dx
                val ny = cy + dy
                val code = if (nx !in 0..boardSize || ny !in 0..boardSize) {
                    '0'
                } else {
                    when (grid[ny * stride + nx]) {
                        P1_FREE -> '1'
                        P2_FREE -> '2'
                        else -> '0'
                    }
                }
                sb.append(code)
            }
        }
        return sb.toString()
    }
}

class AIEngine(
    private val difficultyConfig: AIDifficulty,
    private val weights: AIWeights = AIWeights(),
    private val learningManager: AILearningManager? = null
) {
    constructor(
        difficulty: Int,
        weights: AIWeights = AIWeights(),
        learningManager: AILearningManager? = null
    ) : this(AIDifficulty.fromLevel(difficulty), weights, learningManager)

    private class TimeoutException : Exception()

    // Table de transposition primitive (65 536 entrées, sans allocations par nœud)
    private companion object {
        const val TT_SIZE = 1 shl 16
        const val TT_MASK = TT_SIZE - 1
        const val TT_EMPTY: Byte = -1
        const val TT_EXACT: Byte = 0
        const val TT_LOWER: Byte = 1
        const val TT_UPPER: Byte = 2
        const val MAX_CANDIDATES = 512
        const val MAX_DEPTH = 16
    }

    private val ttKeys = LongArray(TT_SIZE)
    private val ttScores = DoubleArray(TT_SIZE)
    private val ttBestMoves = IntArray(TT_SIZE)
    private val ttDepths = IntArray(TT_SIZE)
    private val ttFlags = ByteArray(TT_SIZE) { TT_EMPTY }

    private val killerMove1 = IntArray(MAX_DEPTH) { -1 }
    private val killerMove2 = IntArray(MAX_DEPTH) { -1 }

    // Tampons de candidats pré-alloués par profondeur
    private val candIndices = Array(MAX_DEPTH) { IntArray(MAX_CANDIDATES) }
    private val candIsRadius1 = Array(MAX_DEPTH) { BooleanArray(MAX_CANDIDATES) }
    private val candScores = Array(MAX_DEPTH) { DoubleArray(MAX_CANDIDATES) }

    private var cachedBoard: SearchBoard? = null
    private var nodesVisited = 0L
    private var deadlineNano = 0L
    private var cancelCheck: () -> Boolean = { false }

    fun calculateBestMove(
        state: GameState,
        isCancelled: () -> Boolean = { false }
    ): Position? {
        if (state.electrons.isEmpty()) {
            return Position(state.boardSize / 2, state.boardSize / 2)
        }

        val board = cachedBoard ?: SearchBoard(state.boardSize).also { cachedBoard = it }
        board.resetFrom(state)

        val aiPlayer = state.currentPlayer
        val aiCode = SearchBoard.playerCode(aiPlayer)
        val lastPlayedIdx = state.electrons.lastOrNull()?.position?.let {
            if (it.x in 0..state.boardSize && it.y in 0..state.boardSize) {
                it.y * board.stride + it.x
            } else -1
        } ?: -1

        val rootCount = board.generateCandidates(
            maxRadius = difficultyConfig.searchRadius,
            outIndices = candIndices[0],
            outIsRadius1 = candIsRadius1[0]
        )
        if (rootCount == 0) return null

        // Réinitialisation des structures de recherche
        ttFlags.fill(TT_EMPTY)
        killerMove1.fill(-1)
        killerMove2.fill(-1)
        nodesVisited = 0L
        cancelCheck = isCancelled
        deadlineNano = System.nanoTime() + difficultyConfig.timeLimitMs * 1_000_000L

        // Pré-tri tactique à la racine avec vérification réelle de capture / défense immédiate
        val validRootCount = prepareRootCandidates(board, aiCode, lastPlayedIdx, rootCount)
        if (validRootCount == 0) {
            // Repli sûr si tous les voisins directs sont en enclave
            val fallbackIdx = candIndices[0][0]
            return Position(fallbackIdx % board.stride, fallbackIdx / board.stride)
        }

        // Si une capture immédiate majeure ou coup unique existe et qu'on est en mode FACILE/MOYEN
        val topImmediateIdx = candIndices[0][0]
        if (validRootCount == 1) {
            return Position(topImmediateIdx % board.stride, topImmediateIdx / board.stride)
        }

        // Iterative Deepening borné par temps (ex: max 800ms en DIFFICILE)
        var bestMoveIdx = topImmediateIdx
        val maxDepth = minOf(difficultyConfig.maxDepth, MAX_DEPTH - 2)
        val rootLimit = minOf(validRootCount, difficultyConfig.branchLimit + 4)

        for (depth in 1..maxDepth) {
            if (isTimeOrCancelExceeded()) break
            try {
                val (moveIdx, _) = searchRootAtDepth(
                    board = board,
                    aiCode = aiCode,
                    depth = depth,
                    rootCount = rootLimit,
                    pvMoveIdx = bestMoveIdx
                )
                if (moveIdx != -1) {
                    bestMoveIdx = moveIdx
                    // Placer le PV move en tête pour l'itération suivante
                    promoteMoveToFront(candIndices[0], candScores[0], validRootCount, moveIdx)
                }
            } catch (_: TimeoutException) {
                break
            }
        }

        // Légère part d'aléatoire uniquement pour le niveau FACILE (si aucune capture critique immédiate)
        if (difficultyConfig.blunderChancePercent > 0 && validRootCount > 1) {
            val topIsHugeCapture = candScores[0][0] >= 40_000_000.0
            if (!topIsHugeCapture && Random.nextInt(100) < difficultyConfig.blunderChancePercent) {
                val pool = minOf(3, validRootCount)
                val chosen = candIndices[0][Random.nextInt(1, pool)]
                return Position(chosen % board.stride, chosen / board.stride)
            }
        }

        return Position(bestMoveIdx % board.stride, bestMoveIdx / board.stride)
    }

    private fun prepareRootCandidates(
        board: SearchBoard,
        aiCode: Byte,
        lastPlayedIdx: Int,
        rawCount: Int
    ): Int {
        val oppCode = SearchBoard.opponentCode(aiCode)
        val indices = candIndices[0]
        val isR1 = candIsRadius1[0]
        val scores = candScores[0]
        var validCount = 0

        for (i in 0 until rawCount) {
            val idx = indices[i]

            // Vérifier légalité + capture immédiate de l'IA
            if (!board.makeMove(idx, aiCode, 0)) {
                continue // Coup suicidaire exclu à la racine
            }
            val aiAfterScore = if (aiCode == SearchBoard.P1_FREE) board.p1Score else board.p2Score
            board.unmakeMove(0)
            val aiBeforeScore = if (aiCode == SearchBoard.P1_FREE) board.p1Score else board.p2Score
            val aiGain = aiAfterScore - aiBeforeScore

            // Vérifier si l'adversaire capturerait en jouant ici (défense critique anti-encerclement)
            var oppGain = 0
            if (board.makeMove(idx, oppCode, 0)) {
                val oppAfterScore = if (oppCode == SearchBoard.P1_FREE) board.p1Score else board.p2Score
                board.unmakeMove(0)
                val oppBeforeScore = if (oppCode == SearchBoard.P1_FREE) board.p1Score else board.p2Score
                oppGain = oppAfterScore - oppBeforeScore
            }

            var heuristic = 0.0
            if (aiGain > 0) heuristic += 50_000_000.0 + aiGain * 5_000_000.0
            if (oppGain > 0) heuristic += 25_000_000.0 + oppGain * 4_000_000.0

            heuristic += scoreMoveFast(board, idx, aiCode, oppCode, isR1[i], lastPlayedIdx, ttMove = -1, depth = 0)

            if (learningManager != null) {
                val patternKey = board.extractPatternKeyAt(idx)
                heuristic += learningManager.getLearnedBonusForKey(patternKey)
            }
            if (difficultyConfig.randomNoise > 0.0) {
                heuristic += Random.nextDouble(-difficultyConfig.randomNoise, difficultyConfig.randomNoise)
            }

            indices[validCount] = idx
            isR1[validCount] = isR1[i]
            scores[validCount] = heuristic
            validCount++
        }

        sortCandidatesDesc(indices, isR1, scores, validCount)
        return validCount
    }

    private fun searchRootAtDepth(
        board: SearchBoard,
        aiCode: Byte,
        depth: Int,
        rootCount: Int,
        pvMoveIdx: Int
    ): Pair<Int, Double> {
        val indices = candIndices[0]
        var bestMove = -1
        var bestScore = -Double.MAX_VALUE
        var alpha = -Double.MAX_VALUE
        val beta = Double.MAX_VALUE

        // Assurer que pvMoveIdx est testé en premier
        promoteMoveToFront(indices, candScores[0], rootCount, pvMoveIdx)

        for (i in 0 until rootCount) {
            if (isTimeOrCancelExceeded()) throw TimeoutException()
            val moveIdx = indices[i]
            val beforeScore = if (aiCode == SearchBoard.P1_FREE) board.p1Score else board.p2Score
            if (!board.makeMove(moveIdx, aiCode, 0)) continue
            val afterScore = if (aiCode == SearchBoard.P1_FREE) board.p1Score else board.p2Score
            val immediateGain = afterScore - beforeScore

            val eval = try {
                alphaBeta(
                    board = board,
                    depth = depth - 1,
                    ply = 1,
                    isMaximizing = false,
                    aiCode = aiCode,
                    alphaInit = alpha,
                    betaInit = beta,
                    lastPlayedIdx = moveIdx
                )
            } catch (e: TimeoutException) {
                board.unmakeMove(0)
                throw e
            }

            board.unmakeMove(0)

            // Préférer une capture immédiate garantie à un gain équivalent retardé
            val adjustedEval = eval + immediateGain * 800.0
            val noisyEval = if (difficultyConfig.randomNoise > 0.0 && immediateGain == 0) {
                adjustedEval + Random.nextDouble(-difficultyConfig.randomNoise * 0.25, difficultyConfig.randomNoise * 0.25)
            } else adjustedEval

            if (noisyEval > bestScore) {
                bestScore = noisyEval
                bestMove = moveIdx
            }
            if (adjustedEval > alpha) {
                alpha = adjustedEval
            }
        }

        return Pair(bestMove, bestScore)
    }

    private fun alphaBeta(
        board: SearchBoard,
        depth: Int,
        ply: Int,
        isMaximizing: Boolean,
        aiCode: Byte,
        alphaInit: Double,
        betaInit: Double,
        lastPlayedIdx: Int
    ): Double {
        nodesVisited++
        if ((nodesVisited and 31L) == 0L && isTimeOrCancelExceeded()) {
            throw TimeoutException()
        }

        if (depth <= 0 || ply >= MAX_DEPTH - 1) {
            return board.evaluate(aiCode, isAiTurnNext = isMaximizing, weights = weights)
        }

        val ttKey = board.zobristHash xor (if (isMaximizing) 0x517CC1B727220A95L else 0L)
        val ttSlot = (ttKey and TT_MASK.toLong()).toInt()
        var ttMove = -1
        var alpha = alphaInit
        var beta = betaInit

        if (ttFlags[ttSlot] != TT_EMPTY && ttKeys[ttSlot] == ttKey) {
            ttMove = ttBestMoves[ttSlot]
            if (ttDepths[ttSlot] >= depth) {
                val ttScore = ttScores[ttSlot]
                when (ttFlags[ttSlot]) {
                    TT_EXACT -> return ttScore
                    TT_LOWER -> if (ttScore > alpha) alpha = ttScore
                    TT_UPPER -> if (ttScore < beta) beta = ttScore
                }
                if (alpha >= beta) return ttScore
            }
        }

        val mover = if (isMaximizing) aiCode else SearchBoard.opponentCode(aiCode)
        val opp = SearchBoard.opponentCode(mover)

        val candCount = board.generateCandidates(
            maxRadius = difficultyConfig.searchRadius,
            outIndices = candIndices[ply],
            outIsRadius1 = candIsRadius1[ply]
        )
        if (candCount == 0) {
            return board.evaluate(aiCode, isAiTurnNext = isMaximizing, weights = weights)
        }

        val indices = candIndices[ply]
        val isR1 = candIsRadius1[ply]
        val scores = candScores[ply]

        for (i in 0 until candCount) {
            scores[i] = scoreMoveFast(board, indices[i], mover, opp, isR1[i], lastPlayedIdx, ttMove, ply)
        }

        val limit = minOf(candCount, difficultyConfig.branchLimit)
        partialSortTopK(indices, isR1, scores, candCount, limit)

        val origAlpha = alpha
        var bestMove = -1
        var bestVal = if (isMaximizing) -Double.MAX_VALUE else Double.MAX_VALUE

        for (i in 0 until limit) {
            val moveIdx = indices[i]
            if (!board.makeMove(moveIdx, mover, ply)) continue

            val eval = try {
                alphaBeta(
                    board = board,
                    depth = depth - 1,
                    ply = ply + 1,
                    isMaximizing = !isMaximizing,
                    aiCode = aiCode,
                    alphaInit = alpha,
                    betaInit = beta,
                    lastPlayedIdx = moveIdx
                )
            } catch (e: TimeoutException) {
                board.unmakeMove(ply)
                throw e
            }

            board.unmakeMove(ply)

            if (isMaximizing) {
                if (eval > bestVal) {
                    bestVal = eval
                    bestMove = moveIdx
                }
                if (eval > alpha) alpha = eval
                if (beta <= alpha) {
                    recordKiller(ply, moveIdx)
                    break
                }
            } else {
                if (eval < bestVal) {
                    bestVal = eval
                    bestMove = moveIdx
                }
                if (eval < beta) beta = eval
                if (beta <= alpha) {
                    recordKiller(ply, moveIdx)
                    break
                }
            }
        }

        // Si tous les coups du sous-ensemble étaient illégaux (enclave)
        if (bestMove == -1) {
            return board.evaluate(aiCode, isAiTurnNext = isMaximizing, weights = weights)
        }

        val flag = when {
            bestVal <= origAlpha -> TT_UPPER
            bestVal >= betaInit -> TT_LOWER
            else -> TT_EXACT
        }
        ttKeys[ttSlot] = ttKey
        ttScores[ttSlot] = bestVal
        ttBestMoves[ttSlot] = bestMove
        ttDepths[ttSlot] = depth
        ttFlags[ttSlot] = flag

        return bestVal
    }

    /**
     * Move Ordering O(1) : PV/TT Move > Killer > Fermeture/Blocage local > Chaîne diagonale > Proximité.
     */
    private fun scoreMoveFast(
        board: SearchBoard,
        idx: Int,
        mover: Byte,
        opp: Byte,
        isRadius1: Boolean,
        lastPlayedIdx: Int,
        ttMove: Int,
        depth: Int
    ): Double {
        if (idx == ttMove) return 1_000_000_000.0
        if (idx == killerMove1[depth]) return 500_000_000.0
        if (idx == killerMove2[depth]) return 400_000_000.0

        val stride = board.stride
        val boardSize = board.boardSize
        val grid = board.grid
        val x = idx % stride
        val y = idx / stride

        var myOrth = 0
        var myDiag = 0
        var oppOrth = 0
        var oppDiag = 0
        var atariBoost = 0.0

        for (dx in -1..1) {
            val nx = x + dx
            if (nx !in 0..boardSize) continue
            for (dy in -1..1) {
                if (dx == 0 && dy == 0) continue
                val ny = y + dy
                if (ny !in 0..boardSize) continue
                val c = grid[ny * stride + nx]
                val isOrth = (dx == 0 || dy == 0)
                if (c == mover) {
                    if (isOrth) {
                        myOrth++
                        val libs = countEmptyOrthNeighbors(grid, stride, boardSize, nx, ny)
                        if (libs <= 1) atariBoost += 15_000.0 else if (libs == 2) atariBoost += 3_500.0
                    } else {
                        myDiag++
                    }
                } else if (c == opp) {
                    if (isOrth) {
                        oppOrth++
                        val libs = countEmptyOrthNeighbors(grid, stride, boardSize, nx, ny)
                        if (libs <= 1) atariBoost += 18_000.0 else if (libs == 2) atariBoost += 4_000.0
                    } else {
                        oppDiag++
                    }
                }
            }
        }

        var score = atariBoost + (if (isRadius1) 300.0 else 0.0)

        // Potentiel de fermeture de boucle (au moins 2 pions alliés autour + ennemi proche)
        val myTotal = myOrth + myDiag
        val oppTotal = oppOrth + oppDiag
        if (myTotal >= 2 && oppTotal >= 1) {
            score += 2500.0 + myTotal * 400.0
        }

        // Potentiel défensif (se glisser dans une brèche ennemie : 2+ pions adverses autour)
        if (oppTotal >= 2) {
            score += 2000.0 + oppTotal * 350.0
        }

        // Pression de contact directe et chaîne diagonale d'encerclement
        score += oppOrth * 320.0 + myDiag * 260.0 + oppDiag * 140.0 + myOrth * 120.0

        // Proximité immédiate au dernier coup joué
        if (lastPlayedIdx >= 0) {
            val lx = lastPlayedIdx % stride
            val ly = lastPlayedIdx / stride
            val dist = maxOf(abs(x - lx), abs(y - ly))
            if (dist <= 2) {
                score += (3 - dist) * 450.0
            }
        }

        return score
    }

    private fun countEmptyOrthNeighbors(
        grid: ByteArray,
        stride: Int,
        boardSize: Int,
        x: Int,
        y: Int
    ): Int {
        var count = 0
        if (x + 1 <= boardSize && grid[y * stride + (x + 1)] == SearchBoard.EMPTY) count++
        if (x - 1 >= 0 && grid[y * stride + (x - 1)] == SearchBoard.EMPTY) count++
        if (y + 1 <= boardSize && grid[(y + 1) * stride + x] == SearchBoard.EMPTY) count++
        if (y - 1 >= 0 && grid[(y - 1) * stride + x] == SearchBoard.EMPTY) count++
        return count
    }

    private fun recordKiller(ply: Int, moveIdx: Int) {
        if (ply in 0 until MAX_DEPTH && killerMove1[ply] != moveIdx) {
            killerMove2[ply] = killerMove1[ply]
            killerMove1[ply] = moveIdx
        }
    }

    private fun isTimeOrCancelExceeded(): Boolean {
        return System.nanoTime() >= deadlineNano || cancelCheck()
    }

    private fun promoteMoveToFront(
        indices: IntArray,
        scores: DoubleArray,
        count: Int,
        targetMove: Int
    ) {
        if (targetMove == -1) return
        for (i in 0 until count) {
            if (indices[i] == targetMove) {
                if (i > 0) {
                    val tmpIdx = indices[0]
                    val tmpScore = scores[0]
                    indices[0] = indices[i]
                    scores[0] = scores[i]
                    indices[i] = tmpIdx
                    scores[i] = tmpScore
                }
                return
            }
        }
    }

    private fun sortCandidatesDesc(
        indices: IntArray,
        isR1: BooleanArray,
        scores: DoubleArray,
        count: Int
    ) {
        for (i in 1 until count) {
            val keyScore = scores[i]
            val keyIdx = indices[i]
            val keyR1 = isR1[i]
            var j = i - 1
            while (j >= 0 && scores[j] < keyScore) {
                scores[j + 1] = scores[j]
                indices[j + 1] = indices[j]
                isR1[j + 1] = isR1[j]
                j--
            }
            scores[j + 1] = keyScore
            indices[j + 1] = keyIdx
            isR1[j + 1] = keyR1
        }
    }

    private fun partialSortTopK(
        indices: IntArray,
        isR1: BooleanArray,
        scores: DoubleArray,
        count: Int,
        k: Int
    ) {
        val limit = minOf(k, count)
        for (i in 0 until limit) {
            var bestPos = i
            var bestScore = scores[i]
            for (j in i + 1 until count) {
                if (scores[j] > bestScore) {
                    bestScore = scores[j]
                    bestPos = j
                }
            }
            if (bestPos != i) {
                val tmpIdx = indices[i]
                indices[i] = indices[bestPos]
                indices[bestPos] = tmpIdx

                val tmpR1 = isR1[i]
                isR1[i] = isR1[bestPos]
                isR1[bestPos] = tmpR1

                scores[bestPos] = scores[i]
                scores[i] = bestScore
            }
        }
    }
}
