package pro.veor.notes;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** Bucket.ru published rates; estimate only, not a balance, quote, or spending cap. */
public final class BucketCost {
    public static final long MIN_OBJECT_BILLABLE_BYTES = 64L << 10;
    public static final long MIN_STORAGE_BILLABLE_BYTES = 100L << 30;
    private static final BigDecimal TIB = BigDecimal.valueOf(1L << 40);
    private static final BigDecimal STORE_RUB_PER_TIB_HOUR = new BigDecimal("0.69");
    private static final BigDecimal EGRESS_RUB_PER_TIB = new BigDecimal("100");
    private static final BigInteger MIN_STORAGE = BigInteger.valueOf(MIN_STORAGE_BILLABLE_BYTES);

    private BucketCost() {}

    /** Ciphertext bytes, including persisted indexes, manifests, and incomplete retained objects. */
    public static long objectBillableBytes(long encryptedObjectBytes) {
        if (encryptedObjectBytes < 0) throw new IllegalArgumentException("negative object bytes");
        return Math.max(MIN_OBJECT_BILLABLE_BYTES, encryptedObjectBytes);
    }

    /** Compare a conservative new-object reservation with one device's assigned share of capacity. */
    public static boolean canAdd(BigInteger retainedBillableBytes, BigInteger additionalBillableBytes,
                                 BigInteger assignedBytes) {
        return nonnegative(retainedBillableBytes).add(nonnegative(additionalBillableBytes))
                .compareTo(nonnegative(assignedBytes)) <= 0;
    }

    /** Projection at an assumed constant retention volume, and assumed total outgoing traffic. */
    public static Estimate estimate(BigInteger retainedBillableBytes, BigInteger egressBytes, long hours) {
        if (hours < 0) throw new IllegalArgumentException("negative hours");
        BigInteger storage = nonnegative(retainedBillableBytes).max(MIN_STORAGE);
        BigDecimal hold = new BigDecimal(storage).multiply(STORE_RUB_PER_TIB_HOUR)
                .multiply(BigDecimal.valueOf(hours)).divide(TIB);
        BigDecimal traffic = new BigDecimal(nonnegative(egressBytes)).multiply(EGRESS_RUB_PER_TIB)
                .divide(TIB);
        return new Estimate(hold, traffic);
    }

    private static BigInteger nonnegative(BigInteger value) {
        if (value == null || value.signum() < 0) throw new IllegalArgumentException("invalid byte count");
        return value;
    }

    public static final class Estimate {
        private final BigDecimal storage, egress;
        private Estimate(BigDecimal storage, BigDecimal egress) {
            this.storage = storage;
            this.egress = egress;
        }
        // Round each displayed number independently; total is derived from unrounded amounts.
        public BigDecimal storageRub() { return display(storage); }
        public BigDecimal egressRub() { return display(egress); }
        public BigDecimal totalRub() { return display(storage.add(egress)); }
        private static BigDecimal display(BigDecimal rub) { return rub.setScale(2, RoundingMode.HALF_UP); }
    }
}
