package au.com.gildo.fm;

/** Live launch choice. Only photo sessions own the Canon shutter. */
enum LtfCaptureMode {
    VIDEO, BURST_AF, BURST_NO_AF;

    static LtfCaptureMode selected(boolean photos, boolean autofocus) {
        return photos ? (autofocus ? BURST_AF : BURST_NO_AF) : VIDEO;
    }
}
