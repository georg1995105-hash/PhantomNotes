package pro.veor.notes.prototype;

final class PdfIsolatedProtocol {
    static final String PACKAGE="pro.veor.notes.isolatedpdfqa";
    static final String SYNTHETIC_CANARY="synthetic_pdf_owner_canary";
    static final int RENDER=1,CRASH_FOR_TEST=2,CANCEL=3,FRAME=4,UNAVAILABLE=5,CRASH_ARMED=6;
    static final int MAX_RASTER_BYTES=PdfReadLease.MAX_PIXELS_PER_SIDE*PdfReadLease.MAX_PIXELS_PER_SIDE*4+16384;
    @SuppressWarnings("deprecation") // API 30–32 have only the older Parcelable overload.
    static <T extends android.os.Parcelable> T parcel(android.os.Bundle all,String key,Class<T> wanted){
        if(android.os.Build.VERSION.SDK_INT>=33)return all.getParcelable(key,wanted);
        android.os.Parcelable value=all.getParcelable(key);
        return wanted.isInstance(value)?wanted.cast(value):null;
    }
    private PdfIsolatedProtocol(){}
}
