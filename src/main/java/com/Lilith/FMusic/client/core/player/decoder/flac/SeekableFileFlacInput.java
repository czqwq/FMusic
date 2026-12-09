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

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Buffered FLAC input for a sequential audio stream.
 */
public final class SeekableFileFlacInput extends AbstractFlacLowLevelInput {

    /*---- Fields ----*/

    // The underlying byte-based input stream to read from.
    private BufferedInputStream stream;

    /*---- Constructors ----*/

    public SeekableFileFlacInput(InputStream stream) {
        super();
        this.stream = new BufferedInputStream(stream);
    }

    /*---- Methods ----*/

    public long getLength() {
        try {
            return stream.available();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    protected int readUnderlying(byte[] buf, int off, int len) throws IOException {
        return stream.read(buf, off, len);
    }

    // Closes the underlying stream.
    public void close() throws IOException {
        if (stream != null) {
            stream.close();
            stream = null;
            super.close();
        }
    }
}
