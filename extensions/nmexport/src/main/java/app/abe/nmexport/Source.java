package app.abe.nmexport;

import java.io.IOException;
import java.io.OutputStream;

/** Where manifests and segments are read from: the app's cache in production, a map in tests. */
interface Source {
    boolean has(String url);

    /** Bytes available from the start of the resource without a gap, or -1 when it is not cached. */
    long contiguousLength(String url);

    /** Writes bytes [off, off+len) of the resource (len &lt; 0: to the end). */
    void copy(String url, long off, long len, OutputStream out) throws IOException;

    byte[] readAll(String url, int max) throws IOException;
}
