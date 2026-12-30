package com.impactest.backend.service;

import java.nio.charset.StandardCharsets;

/**
 * Collects process output using fixed-size head and circular tail byte buffers so
 * memory usage stays bounded while streaming regardless of total output size.
 */
final class BoundedOutputCollector {

    private final byte[] head;
    private final byte[] tail;
    private int headLength;
    private int tailStart;
    private int tailLength;
    private long totalBytes;

    BoundedOutputCollector(int headCapacity, int tailCapacity) {
        this.head = new byte[headCapacity];
        this.tail = new byte[tailCapacity];
    }

    synchronized void append(byte[] buffer, int offset, int length) {
        if (length <= 0) {
            return;
        }
        totalBytes += length;

        int remainingOffset = offset;
        int remainingLength = length;

        if (headLength < head.length) {
            int toCopy = Math.min(head.length - headLength, remainingLength);
            System.arraycopy(buffer, remainingOffset, head, headLength, toCopy);
            headLength += toCopy;
            remainingOffset += toCopy;
            remainingLength -= toCopy;
        }

        if (remainingLength == 0 || tail.length == 0) {
            return;
        }

        if (remainingLength >= tail.length) {
            System.arraycopy(
                    buffer,
                    remainingOffset + remainingLength - tail.length,
                    tail,
                    0,
                    tail.length);
            tailStart = 0;
            tailLength = tail.length;
            return;
        }

        int writePos = (tailStart + tailLength) % tail.length;
        int firstChunk = Math.min(tail.length - writePos, remainingLength);
        System.arraycopy(buffer, remainingOffset, tail, writePos, firstChunk);
        int secondChunk = remainingLength - firstChunk;
        if (secondChunk > 0) {
            System.arraycopy(buffer, remainingOffset + firstChunk, tail, 0, secondChunk);
        }

        int newTailLength = tailLength + remainingLength;
        if (newTailLength > tail.length) {
            tailStart = (tailStart + (newTailLength - tail.length)) % tail.length;
            tailLength = tail.length;
        } else {
            tailLength = newTailLength;
        }
    }

    synchronized String buildOutput() {
        if (totalBytes == 0) {
            return "";
        }
        if (tailLength == 0) {
            return new String(head, 0, headLength, StandardCharsets.UTF_8).trim();
        }

        byte[] tailBytes = unwrapTail();
        long omittedBytes = totalBytes - headLength - tailLength;
        if (omittedBytes <= 0) {
            byte[] combined = new byte[headLength + tailBytes.length];
            System.arraycopy(head, 0, combined, 0, headLength);
            System.arraycopy(tailBytes, 0, combined, headLength, tailBytes.length);
            return new String(combined, StandardCharsets.UTF_8).trim();
        }

        String headText = new String(head, 0, headLength, StandardCharsets.UTF_8);
        String tailText = new String(tailBytes, StandardCharsets.UTF_8);
        return (headText + "\n... [truncated " + omittedBytes + " bytes] ...\n" + tailText).trim();
    }

    private byte[] unwrapTail() {
        byte[] result = new byte[tailLength];
        if (tailLength < tail.length || tailStart == 0) {
            System.arraycopy(tail, tailStart, result, 0, tailLength);
            return result;
        }
        int firstChunk = tail.length - tailStart;
        System.arraycopy(tail, tailStart, result, 0, firstChunk);
        System.arraycopy(tail, 0, result, firstChunk, tailLength - firstChunk);
        return result;
    }
}
