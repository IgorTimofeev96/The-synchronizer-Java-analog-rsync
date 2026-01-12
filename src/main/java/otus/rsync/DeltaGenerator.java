package otus.rsync;

import java.io.*;
import java.util.*;

public class DeltaGenerator {
    public static List<DeltaBlock> generateDelta(File sourceFile, List<Integer> differentBlocks, int blockSize) throws IOException {
        if (sourceFile == null || differentBlocks == null) {
            throw new IllegalArgumentException("Source file and differentBlocks cannot be null");
        }
        List<DeltaBlock> delta = new ArrayList<>();
        List<byte[]> blocks = FileUtils.readFileInBlocks(sourceFile, blockSize);
        differentBlocks.sort(Integer::compareTo);
        for (int blockIndex : differentBlocks) {
            if (blockIndex >= 0) {
                byte[] blockData;
                if (blockIndex < blocks.size()) {
                    blockData = blocks.get(blockIndex);
                    if (blockData == null) {
                        blockData = new byte[0];
                    }
                } else {
                    blockData = new byte[0];
                }
                delta.add(new DeltaBlock(blockIndex, blockData));
            }
        }
        return delta;
    }

    public static void applyDelta(File destFile, List<DeltaBlock> delta, int blockSize) throws IOException {
        if (delta == null) {
            throw new IllegalArgumentException("Delta cannot be null");
        }
        if (destFile == null) {
            return;
        }
        List<byte[]> existingBlocks = new ArrayList<>();
        if (destFile.exists()) {
            existingBlocks = FileUtils.readFileInBlocks(destFile, blockSize);
        }
        int maxIndex = -1;
        for (DeltaBlock deltaBlock : delta) {
            int index = deltaBlock.getBlockIndex();
            if (index < 0) {
                continue;
            }
            maxIndex = Math.max(maxIndex, index);
            while (existingBlocks.size() <= index) {
                existingBlocks.add(new byte[0]);
            }
            byte[] data = deltaBlock.getData();
            existingBlocks.set(index, data != null ? data : new byte[0]);
        }
        if (maxIndex >= 0 && existingBlocks.size() > maxIndex + 1) {
            existingBlocks = existingBlocks.subList(0, maxIndex + 1);
        }
        FileUtils.createParentDirectories(destFile);
        try (FileOutputStream fos = new FileOutputStream(destFile);
             BufferedOutputStream bos = new BufferedOutputStream(fos)) {
            for (byte[] block : existingBlocks) {
                if (block != null) {
                    bos.write(block);
                }
            }
        }
    }

    public static class DeltaBlock implements Serializable {
        private static final long serialVersionUID = 1L;
        private final int blockIndex;
        private final byte[] data;

        public DeltaBlock(int blockIndex, byte[] data) {
            this.blockIndex = blockIndex;
            this.data = data != null ? data.clone() : new byte[0];
        }

        public int getBlockIndex() {
            return blockIndex;
        }

        public byte[] getData() {
            return data != null ? data.clone() : new byte[0];
        }
    }
}
