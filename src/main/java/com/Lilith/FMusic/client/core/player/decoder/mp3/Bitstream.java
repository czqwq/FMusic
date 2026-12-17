/*
 * 11/19/04 1.0 moved to LGPL.
 * 11/17/04 Uncomplete frames discarded. E.B, javalayer@javazoom.net
 * 12/05/03 ID3v2 tag returned. E.B, javalayer@javazoom.net
 * 12/12/99 Based on Ibitstream. Exceptions thrown on errors,
 * Temporary removed seek functionality. mdm@techie.com
 * 02/12/99 : Java Conversion by E.B , javalayer@javazoom.net
 * 04/14/97 : Added function prototypes for new syncing and seeking
 * mechanisms. Also made this file portable. Changes made by Jeff Tsay
 * @(#) ibitstream.h 1.5, last edit: 6/15/94 16:55:34
 * @(#) Copyright (C) 1993, 1994 Tobias Bading (bading@cs.tu-berlin.de)
 * @(#) Berlin University of Technology
 * -----------------------------------------------------------------------
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU Library General Public License as published
 * by the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Library General Public License for more details.
 * You should have received a copy of the GNU Library General Public
 * License along with this program; if not, write to the Free Software
 * Foundation, Inc., 675 Mass Ave, Cambridge, MA 02139, USA.
 * ----------------------------------------------------------------------
 */

package com.Lilith.FMusic.client.core.player.decoder.mp3;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;

/**
 * The <code>Bistream</code> class is responsible for parsing
 * an MPEG audio bitstream.
 *
 * <b>REVIEW:</b> much of the parsing currently occurs in the
 * various decoders. This should be moved into this class and associated
 * inner classes.
 */
public final class Bitstream implements BitstreamErrors {

    /**
     * Maximum size of the frame buffer.
     */
    private static final int BUFFER_INT_SIZE = 433;
    /**
     * Synchronization control constant for the initial
     * synchronization to the start of a frame.
     */
    static byte INITIAL_SYNC = 0;

    // max. 1730 bytes per frame: 144 * 384kbit/s / 32000 Hz + 2 Bytes CRC
    /**
     * Synchronization control constant for non-initial frame
     * synchronizations.
     */
    static byte STRICT_SYNC = 1;
    /**
     * The frame buffer that holds the data for the current frame.
     */
    private final int[] framebuffer = new int[BUFFER_INT_SIZE];
    private final int[] bitmask = { 0, // dummy
        0x00000001, 0x00000003, 0x00000007, 0x0000000F, 0x0000001F, 0x0000003F, 0x0000007F, 0x000000FF, 0x000001FF,
        0x000003FF, 0x000007FF, 0x00000FFF, 0x00001FFF, 0x00003FFF, 0x00007FFF, 0x0000FFFF, 0x0001FFFF };
    private final Header header = new Header();
    private final byte[] syncbuf = new byte[4];
    private boolean trailingId3v1;
    /**
     * The bytes read from the stream.
     */
    private final byte[] frame_bytes = new byte[BUFFER_INT_SIZE * 4];
    private final Crc16[] crc = new Crc16[1];
    // private int current_frame_number;
    // private int last_frame_number;
    private final PushbackInputStream source;
    /**
     * Number of valid bytes in the frame buffer.
     */
    private int framesize;
    /**
     * Index into <code>framebuffer</code> where the next bits are
     * retrieved.
     */
    private int wordpointer;
    /**
     * Number (0-31, from MSB to LSB) of next bit for get_bits()
     */
    private int bitindex;
    /**
     * The current specified syncword
     */
    private int syncword;
    /**
     *
     */
    private boolean single_ch_mode;
    private boolean firstframe;

    /**
     * Construct a IBitstream that reads data from a
     * given InputStream.
     */
    public Bitstream(InputStream player) throws IOException {
        firstframe = true;
        source = new PushbackInputStream(player, BUFFER_INT_SIZE * 4 + 129);
        skipId3();
        closeFrame();
    }

    // FMusicPlayer does not support mark/reset. Preserve the first MPEG header even on short reads.
    private void skipId3() throws IOException {
        byte[] header = new byte[10];
        int n = 0;
        while (n < header.length) {
            int count = source.read(header, n, header.length - n);
            if (count <= 0) break;
            n += count;
        }
        if (n < 10 || header[0] != 'I' || header[1] != 'D' || header[2] != '3') {
            source.unread(header, 0, n);
            return;
        }
        int remaining = 0;
        for (int i = 6; i < 10; i++) {
            if (header[i] < 0) throw new IOException("Invalid ID3 size");
            remaining = (remaining << 7) | header[i];
        }
        while (remaining > 0) {
            int count = source.read(frame_bytes, 0, Math.min(frame_bytes.length, remaining));
            if (count <= 0) throw new EOFException("Truncated ID3 tag");
            remaining -= count;
        }
        if (header[3] == 4 && (header[5] & 0x10) != 0) {
            for (int i = 0; i < 10; i++) {
                if (source.read() < 0) throw new EOFException("Truncated ID3 footer");
            }
        }
    }

    /**
     * Close the Bitstream.
     *
     * @throws BitstreamException
     */
    public void close() throws BitstreamException {
        try {
            source.close();
        } catch (IOException ex) {
            throw newBitstreamException(STREAM_ERROR, ex);
        }
    }

    /**
     * Reads and parses the next frame from the input source.
     *
     * @return the Header describing details of the frame read,
     *         or null if the end of the stream has been reached.
     */
    public Header readFrame() throws Exception {
        if (trailingId3v1) return null;
        Header result = null;
        try {
            result = readNextFrame();
            // E.B, Parse VBR (if any) first frame.
            if (firstframe && result != null) {
                result.parseVBR(frame_bytes);
                firstframe = false;
            }
        } catch (BitstreamException ex) {
            if ((ex.getErrorCode() == INVALIDFRAME)) {
                // Try to skip this frame.
                // System.out.println("INVALIDFRAME");
                try {
                    closeFrame();
                    result = readNextFrame();
                } catch (BitstreamException e) {
                    if ((e.getErrorCode() != STREAM_EOF)) {
                        // wrap original exception so stack trace is maintained.
                        throw newBitstreamException(e.getErrorCode(), e);
                    }
                }
            } else if ((ex.getErrorCode() != STREAM_EOF)) {
                // wrap original exception so stack trace is maintained.
                throw newBitstreamException(ex.getErrorCode(), ex);
            }
        }
        return result;
    }

    /**
     * Read next MP3 frame.
     *
     * @return MP3 frame header.
     * @throws Exception
     */
    private Header readNextFrame() throws Exception {
        if (framesize == -1) {
            nextFrame();
        }
        return header;
    }

    /**
     * Read next MP3 frame.
     *
     * @throws Exception
     */
    private void nextFrame() throws Exception {
        // entire frame is read by the header class.
        header.read_header(this, crc);
    }

    /**
     * Unreads the bytes read from the frame.
     *
     * @throws Exception
     */
    // REVIEW: add new error codes for this.
    public void unreadFrame() throws BitstreamException {
        if (wordpointer == -1 && bitindex == -1 && (framesize > 0)) {
            try {
                source.unread(frame_bytes, 0, framesize);
            } catch (IOException ex) {
                throw newBitstreamException(STREAM_ERROR);
            }
        }
    }

    /**
     * Close MP3 frame.
     */
    public void closeFrame() {
        framesize = -1;
        wordpointer = -1;
        bitindex = -1;
    }

    /**
     * Determines if the next 4 bytes of the stream represent a
     * frame header.
     */
    public boolean isSyncCurrentPosition(int syncmode) throws Exception {
        int read = readBytes(syncbuf, 0, 4);
        int headerstring = ((syncbuf[0] << 24) & 0xFF000000) | ((syncbuf[1] << 16) & 0x00FF0000)
            | ((syncbuf[2] << 8) & 0x0000FF00)
            | (syncbuf[3] & 0x000000FF);

        if (read == 4 && syncbuf[0] == 'T' && syncbuf[1] == 'A' && syncbuf[2] == 'G') {
            byte[] probe = new byte[129];
            System.arraycopy(syncbuf, 0, probe, 0, 4);
            int total = 4 + readBytes(probe, 4, 124);
            if (total == 128) {
                int following = source.read();
                if (following < 0) {
                    trailingId3v1 = true;
                    return true;
                }
                probe[128] = (byte) following;
                total++;
            }
            source.unread(probe, 0, total);
            return false;
        }

        source.unread(syncbuf, 0, read);
        if (read == 0) return true;
        return read == 4 && isSyncMark(headerstring, syncmode, syncword);
    }

    protected BitstreamException newBitstreamException(int errorcode) {
        return new BitstreamException(errorcode, null);
    }

    protected BitstreamException newBitstreamException(int errorcode, Throwable throwable) {
        return new BitstreamException(errorcode, throwable);
    }

    /**
     * Get next 32 bits from bitstream.
     * They are stored in the headerstring.
     * syncmod allows Synchro flag ID
     * The returned value is False at the end of stream.
     */

    int syncHeader(byte syncmode) throws Exception {
        boolean sync;
        int headerstring;
        // read additional 2 bytes
        int bytesRead = readBytes(syncbuf, 0, 3);

        if (bytesRead != 3) throw newBitstreamException(STREAM_EOF, null);

        headerstring = ((syncbuf[0] << 16) & 0x00FF0000) | ((syncbuf[1] << 8) & 0x0000FF00)
            | ((syncbuf[2]) & 0x000000FF);

        do {
            headerstring <<= 8;

            if (readBytes(syncbuf, 3, 1) != 1) throw newBitstreamException(STREAM_EOF, null);

            headerstring |= (syncbuf[3] & 0x000000FF);

            sync = isSyncMark(headerstring, syncmode, syncword);
        } while (!sync);

        return headerstring;
    }

    public boolean isSyncMark(int headerstring, int syncmode, int word) {
        boolean sync;

        if (syncmode == INITIAL_SYNC) {
            sync = ((headerstring & 0xFFE00000) == 0xFFE00000); // SZD: MPEG 2.5
        } else {
            sync = ((headerstring & 0xFFF80C00) == word)
                && (((headerstring & 0x000000C0) == 0x000000C0) == single_ch_mode);
        }

        // filter out invalid sample rate
        if (sync) sync = (((headerstring >>> 10) & 3) != 3);
        // filter out invalid layer
        if (sync) sync = (((headerstring >>> 17) & 3) != 0);
        // filter out invalid version
        if (sync) sync = (((headerstring >>> 19) & 3) != 1);

        return sync;
    }

    /**
     * Reads the data for the next frame. The frame is not parsed
     * until parse frame is called.
     */
    int read_frame_data(int bytesize) throws Exception {
        int numread = readFully(frame_bytes, 0, bytesize);
        framesize = bytesize;
        wordpointer = -1;
        bitindex = -1;
        return numread;
    }

    /**
     * Parses the data previously read with read_frame_data().
     */
    void parse_frame() {
        // Convert Bytes read to int
        int b = 0;
        byte[] byteread = frame_bytes;
        int bytesize = framesize;

        for (int k = 0; k < bytesize; k = k + 4) {
            byte b0;
            byte b1 = 0;
            byte b2 = 0;
            byte b3 = 0;
            b0 = byteread[k];
            if (k + 1 < bytesize) b1 = byteread[k + 1];
            if (k + 2 < bytesize) b2 = byteread[k + 2];
            if (k + 3 < bytesize) b3 = byteread[k + 3];
            framebuffer[b++] = ((b0 << 24) & 0xFF000000) | ((b1 << 16) & 0x00FF0000)
                | ((b2 << 8) & 0x0000FF00)
                | (b3 & 0x000000FF);
        }
        wordpointer = 0;
        bitindex = 0;
    }

    /**
     * Read bits from buffer into the lower bits of an unsigned int.
     * The LSB contains the latest read bit of the stream.
     * (1 <= number_of_bits <= 16)
     */
    public int get_bits(int number_of_bits) {
        int returnvalue;
        int sum = bitindex + number_of_bits;

        // E.B
        // There is a problem here, wordpointer could be -1 ?!
        if (wordpointer < 0) wordpointer = 0;
        // E.B : End.

        if (sum <= 32) {
            // all bits contained in *wordpointer
            returnvalue = (framebuffer[wordpointer] >>> (32 - sum)) & bitmask[number_of_bits];
            // returnvalue = (wordpointer[0] >> (32 - sum)) & bitmask[number_of_bits];
            if ((bitindex += number_of_bits) == 32) {
                bitindex = 0;
                wordpointer++; // added by me!
            }
            return returnvalue;
        }

        int Right = (framebuffer[wordpointer] & 0x0000FFFF);
        wordpointer++;
        int Left = (framebuffer[wordpointer] & 0xFFFF0000);
        returnvalue = ((Right << 16) & 0xFFFF0000) | ((Left >>> 16) & 0x0000FFFF);

        returnvalue >>>= 48 - sum; // returnvalue >>= 16 - (number_of_bits - (32 - bitindex))
        returnvalue &= bitmask[number_of_bits];
        bitindex = sum - 32;
        return returnvalue;
    }

    /**
     * Set the word we want to sync the header to.
     * In Big-Endian byte order
     */
    void set_syncword(int syncword0) {
        syncword = syncword0 & 0xFFFFFF3F;
        single_ch_mode = ((syncword0 & 0x000000C0) == 0x000000C0);
    }

    /**
     * Reads the exact number of bytes from the source
     * input stream into a byte array.
     *
     * @param b    The byte array to read the specified number
     *             of bytes into.
     * @param offs The index in the array where the first byte
     *             read should be stored.
     * @param len  the number of bytes to read.
     * @throws BitstreamException is thrown if the specified
     *                            number of bytes could not be read from the stream.
     */
    private int readFully(byte[] b, int offs, int len) throws Exception {
        int nRead = 0;
        while (len > 0) {
            int bytesread = source.read(b, offs, len);
            if (bytesread < 0) throw new EOFException("Truncated MPEG audio frame");
            if (bytesread == 0) {
                int value = source.read();
                if (value < 0) throw new EOFException("Truncated MPEG audio frame");
                b[offs++] = (byte) value;
                nRead++;
                len--;
                continue;
            }
            nRead = nRead + bytesread;
            offs += bytesread;
            len -= bytesread;
        }
        return nRead;
    }

    /**
     * Simlar to readFully, but doesn't throw exception when
     * EOF is reached.
     */
    private int readBytes(byte[] b, int offs, int len) throws Exception {
        int totalBytesRead = 0;
        while (len > 0) {
            int bytesread = source.read(b, offs, len);
            if (bytesread < 0) break;
            if (bytesread == 0) {
                int value = source.read();
                if (value < 0) break;
                b[offs++] = (byte) value;
                totalBytesRead++;
                len--;
                continue;
            }
            totalBytesRead += bytesread;
            offs += bytesread;
            len -= bytesread;
        }
        return totalBytesRead;
    }
}
