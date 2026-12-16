/*
 * FLAC library (Java)
 * Copyright (c) Project Nayuki
 * https://www.nayuki.io/page/flac-library-java
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Lesser General Public License for more details.
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program (see COPYING.txt and COPYING.LESSER.txt).
 * If not, see <http://www.gnu.org/licenses/>.
 */

package com.Lilith.FMusic.client.core.player.decoder.flac;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;

import com.Lilith.FMusic.client.core.player.decoder.BuffPack;
import com.Lilith.FMusic.client.core.player.decoder.IDecoder;

/**
 * Handles high-level decoding and seeking in FLAC files. Also returns metadata blocks.
 * Every object is stateful, not thread-safe, and needs to be closed. Sample usage:
 *
 * <pre>
 * // Create a decoder
 * FlacDecoder dec = new FlacDecoder(...);
 *
 * &#x2F;/ Make the decoder process all metadata blocks internally.
 * &#x2F;/ We could capture the returned data for extra processing.
 * &#x2F;/ We must read all metadata before reading audio data.
 * while (dec.readAndHandleMetadataBlock() != null);
 *
 * &#x2F;/ Read audio samples starting from beginning
 * int[][] samples = (...);
 * dec.readAudioBlock(samples, ...);
 * dec.readAudioBlock(samples, ...);
 * dec.readAudioBlock(samples, ...);
 *
 * &#x2F;/ Seek to some position and continue reading
 * dec.seekAndReadAudioBlock(..., samples, ...);
 * dec.readAudioBlock(samples, ...);
 * dec.readAudioBlock(samples, ...);
 *
 * &#x2F;/ Close underlying file stream
 * dec.close();
 * </pre>
 *
 * @see FrameDecoder
 * @see FlacLowLevelInput
 */
public final class FlacDecoder implements AutoCloseable, IDecoder {

    private final InputStream stream;
    private final BooleanSupplier active;
    /*---- Fields ----*/
    private final BuffPack pack = new BuffPack();
    public StreamInfo streamInfo;
    public SeekTable seekTable;
    private FlacLowLevelInput input;
    private long metadataEndPos;

    /*---- Constructors ----*/
    private FrameDecoder frameDec;

    /*---- Methods ----*/
    private int[][] samples;
    private byte[] sampleBytes;
    private long samplePosition;
    private int frameSamples;
    private int frameOffset;
    private long decodedFrames;
    private long decodedSamples;
    private Boolean variableBlockStrategy;
    private IOException terminalFailure;

    public FlacDecoder(InputStream stream) {
        this(stream, () -> true);
    }

    public FlacDecoder(InputStream stream, BooleanSupplier active) {
        this.stream = stream;
        this.active = active;
    }

    // Reads, handles, and returns the next metadata block. Returns a pair (Integer type, byte[] data) if the
    // next metadata block exists, otherwise returns null if the final metadata block was previously read.
    // In addition to reading and returning data, this method also updates the internal state
    // of this object to reflect the new data seen, and throws exceptions for situations such as
    // not starting with a stream info metadata block or encountering duplicates of certain blocks.
    public Object[] readAndHandleMetadataBlock() throws IOException {
        if (metadataEndPos != -1) return null; // All metadata already consumed

        // Read entire block
        boolean last = input.readUint(1) != 0;
        int type = input.readUint(7);
        int length = input.readUint(24);
        byte[] data = new byte[length];
        input.readFully(data);

        // Handle recognized block
        if (type == 0) {
            if (streamInfo != null) throw new DataFormatException("Duplicate stream info metadata block");
            streamInfo = new StreamInfo(data);
        } else {
            if (streamInfo == null) throw new DataFormatException("Expected stream info metadata block");
            if (type == 3) {
                if (seekTable != null) throw new DataFormatException("Duplicate seek table metadata block");
                seekTable = new SeekTable(data);
            }
        }

        if (last) {
            metadataEndPos = input.getPosition();
            frameDec = new FrameDecoder(input, streamInfo.sampleDepth);
        }
        return new Object[] { type, data };
    }

    // Reads and decodes the next block of audio samples into the given buffer,
    // returning the number of samples in the block. The return value is 0 if the read
    // started at the end of stream, or a number in the range [1, 65536] for a valid block.
    // All metadata blocks must be read before starting to read audio blocks.
    public int readAudioBlock(int[][] samples, int off) throws IOException {
        if (frameDec == null) throw new IllegalStateException("Metadata blocks not fully consumed yet");
        if (terminalFailure != null) throw terminalFailure;
        if (!active.getAsBoolean()) throw new InterruptedIOException("FLAC playback cancelled");

        FrameInfo frame;
        try {
            frame = frameDec.readFrame(samples, off);
        } catch (DataFormatException e) {
            frame = e.getCompleteFrame();
            if (frame == null) {
                terminalFailure = new IOException("Invalid FLAC frame; stream position is no longer trustworthy", e);
                throw terminalFailure;
            }
            for (int channel = 0; channel < frame.numChannels; channel++) {
                java.util.Arrays.fill(samples[channel], off, off + frame.blockSize, 0);
            }
        } catch (IOException e) {
            if (!(e instanceof InterruptedIOException)) terminalFailure = e;
            throw e;
        } catch (RuntimeException e) {
            terminalFailure = new IOException("Invalid FLAC frame data", e);
            throw terminalFailure;
        }
        if (frame == null) {
            if (streamInfo.numSamples != 0 && decodedSamples != streamInfo.numSamples) {
                terminalFailure = new EOFException("FLAC ended before its declared sample count");
                throw terminalFailure;
            }
            return 0;
        }

        try {
            streamInfo.checkFrame(frame);
            boolean variable = frame.sampleOffset >= 0;
            if (variableBlockStrategy == null) variableBlockStrategy = variable;
            else if (variableBlockStrategy.booleanValue() != variable)
                throw new DataFormatException("FLAC block strategy changed within stream");
            if (variable) {
                if (frame.sampleOffset != decodedSamples)
                    throw new DataFormatException("Unexpected FLAC sample offset");
            } else if (frame.frameIndex != decodedFrames) {
                throw new DataFormatException("Unexpected FLAC frame index");
            }
            long nextSamples = decodedSamples + frame.blockSize;
            if (streamInfo.numSamples != 0 && nextSamples > streamInfo.numSamples)
                throw new DataFormatException("FLAC frame exceeds declared sample count");
            decodedFrames++;
            decodedSamples = nextSamples;
            return frame.blockSize;
        } catch (DataFormatException e) {
            terminalFailure = new IOException("Invalid FLAC frame sequence", e);
            throw terminalFailure;
        }
    }

    private boolean hasSamples() throws IOException {
        if (frameOffset == frameSamples) {
            frameSamples = readAudioBlock(samples, 0);
            frameOffset = 0;
        }
        return frameOffset < frameSamples;
    }

    @Override
    public BuffPack decodeFrame() throws IOException {
        if (!hasSamples()) return null;
        int shift = streamInfo.sampleDepth - 16;
        int sampleBytesLen = 0;
        for (int i = frameOffset; i < frameSamples; i++) {
            for (int ch = 0; ch < streamInfo.numChannels; ch++) {
                int val = samples[ch][i];
                val = shift >= 0 ? val >> shift : val << -shift;
                sampleBytes[sampleBytesLen++] = (byte) val;
                sampleBytes[sampleBytesLen++] = (byte) (val >>> 8);
            }
        }
        samplePosition += frameSamples - frameOffset;
        frameOffset = frameSamples;
        pack.len = sampleBytesLen;
        pack.buff = sampleBytes;
        return pack;
    }

    // Closes the underlying input streams and discards object data.
    // This decoder object becomes invalid for any method calls or field usages.
    public void close() throws IOException {
        if (input != null) {
            streamInfo = null;
            seekTable = null;
            frameDec = null;
            input.close();
            input = null;
        }
    }

    @Override
    public boolean set() throws Exception {
        input = new SeekableFileFlacInput(stream);

        // Read basic header
        if (input.readUint(32) != 0x664C6143) // Magic string "fLaC"
        {
            return false;
        }
        metadataEndPos = -1;

        while (readAndHandleMetadataBlock() != null) {

        }
        samples = new int[streamInfo.numChannels][65536];
        sampleBytes = new byte[65536 * streamInfo.numChannels * 2];
        samplePosition = 0;
        decodedFrames = 0;
        decodedSamples = 0;
        variableBlockStrategy = null;
        terminalFailure = null;
        frameSamples = 0;
        frameOffset = 0;

        return true;
    }

    @Override
    public int getOutputFrequency() {
        return streamInfo.sampleRate;
    }

    @Override
    public int getOutputChannels() {
        return streamInfo.numChannels;
    }

    @Override
    public void set(int time) throws IOException {
        long target = (long) Math.max(0, time) * streamInfo.sampleRate / 1000L;
        if (target < samplePosition) throw new IOException("Reopen the FLAC stream to seek backwards");
        while (samplePosition < target) {
            if (!hasSamples()) throw new EOFException("FLAC ended before the requested playback position");
            int skip = (int) Math.min(target - samplePosition, frameSamples - frameOffset);
            samplePosition += skip;
            frameOffset += skip;
        }
    }
}
