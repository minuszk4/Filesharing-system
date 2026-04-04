package bittorrent.protocol;

import java.util.*;

/**
 * Piece selection strategies for BitTorrent download.
 * Implements rarest-first, sequential, and endgame modes.
 */
public class PieceSelection {

    public static final int BLOCK_SIZE = 16384; // 16 KB default block size
    public static final int ENDGAME_THRESHOLD = 5; // Switch to endgame when <= 5 pieces remain

    /**
     * Select next piece using rarest-first algorithm.
     * Returns the piece with the lowest availability (fewest peers have it).
     */
    public static int selectRarestFirst(BitSet neededPieces, Map<Integer, Integer> pieceAvailability) {
        int rarestPiece = -1;
        int minAvailability = Integer.MAX_VALUE;

        for (int i = neededPieces.nextSetBit(0); i >= 0; i = neededPieces.nextSetBit(i + 1)) {
            int availability = pieceAvailability.getOrDefault(i, Integer.MAX_VALUE);
            if (availability < minAvailability && availability < Integer.MAX_VALUE) {
                minAvailability = availability;
                rarestPiece = i;
            }
        }

        return rarestPiece;
    }

    /**
     * Select piece sequentially (for initial download phase).
     * Returns the first piece in the set.
     */
    public static int selectSequential(BitSet neededPieces) {
        return neededPieces.nextSetBit(0);
    }

    /**
     * Select random piece from needed pieces.
     */
    public static int selectRandom(BitSet neededPieces) {
        List<Integer> available = new ArrayList<>();
        for (int i = neededPieces.nextSetBit(0); i >= 0; i = neededPieces.nextSetBit(i + 1)) {
            available.add(i);
        }
        if (available.isEmpty()) {
            return -1;
        }
        return available.get(new Random().nextInt(available.size()));
    }

    /**
     * Adaptive piece selection:
     * - Start with sequential (builds initial pieces)
     * - Switch to rarest-first after a few pieces
     * - Use endgame mode when close to completion
     */
    public static int selectAdaptive(BitSet neededPieces,
                                     Map<Integer, Integer> pieceAvailability,
                                     int downloadedCount) {
        int remaining = neededPieces.cardinality();

        // Endgame mode - when very few pieces remain
        if (remaining <= ENDGAME_THRESHOLD) {
            return selectSequential(neededPieces); // Request all remaining from everyone
        }

        // Sequential start - first 3 pieces
        if (downloadedCount < 3) {
            return selectSequential(neededPieces);
        }

        // Rarest-first for main download
        int rarest = selectRarestFirst(neededPieces, pieceAvailability);
        if (rarest >= 0) {
            return rarest;
        }

        // Fallback to sequential
        return selectSequential(neededPieces);
    }

    /**
     * Calculate piece availability (how many peers have each piece).
     */
    public static Map<Integer, Integer> calculateAvailability(List<BitSet> peerBitfields) {
        Map<Integer, Integer> availability = new HashMap<>();

        for (BitSet bitfield : peerBitfields) {
            for (int i = bitfield.nextSetBit(0); i >= 0; i = bitfield.nextSetBit(i + 1)) {
                availability.merge(i, 1, Integer::sum);
            }
        }

        return availability;
    }

    /**
     * Check if all peers are snubbing (stopped sending data).
     */
    public static boolean areAllPeersSnubbing(List<Boolean> peerSnubStates) {
        if (peerSnubStates.isEmpty()) {
            return false;
        }
        for (boolean snubbing : peerSnubStates) {
            if (!snubbing) {
                return false;
            }
        }
        return true;
    }

    /**
     * Get list of pieces requested from a specific peer.
     */
    public static List<int[]> getBlocksForPiece(int pieceIndex, int pieceLength, int blockSize) {
        List<int[]> blocks = new ArrayList<>();
        int offset = 0;

        while (offset < pieceLength) {
            int length = Math.min(blockSize, pieceLength - offset);
            blocks.add(new int[]{pieceIndex, offset, length});
            offset += length;
        }

        return blocks;
    }

    /**
     * Calculate how many blocks a piece has.
     */
    public static int countBlocksForPiece(int pieceLength, int blockSize) {
        return (pieceLength + blockSize - 1) / blockSize;
    }
}
