package pro.veor.notes;

import java.math.BigInteger;

public final class BucketCostTest {
    private static BigInteger n(long value) { return BigInteger.valueOf(value); }
    private static void is(boolean value) {
        if (!value) throw new AssertionError();
    }
    private static void rejected(Runnable operation) {
        try {
            operation.run();
        } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("invalid input accepted");
    }

    public static void main(String[] args) {
        final long gib = 1L << 30;
        final long tib = 1L << 40;
        is(BucketCost.objectBillableBytes(17) == 65536);
        is(BucketCost.objectBillableBytes(0) == 65536);
        is(BucketCost.objectBillableBytes(65536) == 65536);
        is(BucketCost.objectBillableBytes(65537) == 65537);
        is(BucketCost.objectBillableBytes(Long.MAX_VALUE) == Long.MAX_VALUE);
        rejected(() -> BucketCost.objectBillableBytes(-1));
        BucketCost.Estimate baseline = BucketCost.estimate(n(0), n(0), 720);
        is(baseline.storageRub().toPlainString().equals("48.52"));
        is(baseline.egressRub().toPlainString().equals("0.00"));
        BucketCost.Estimate combined = BucketCost.estimate(n(100 * gib), n(100 * gib), 720);
        is(combined.storageRub().toPlainString().equals("48.52"));
        is(combined.egressRub().toPlainString().equals("9.77"));
        is(combined.totalRub().toPlainString().equals("58.28"));
        BucketCost.Estimate full = BucketCost.estimate(n(tib), n(tib), 720);
        is(full.storageRub().toPlainString().equals("496.80"));
        is(full.totalRub().toPlainString().equals("596.80"));
        is(BucketCost.estimate(n(0), n(tib), 0).totalRub().toPlainString().equals("100.00"));
        is(BucketCost.canAdd(n(69), n(31), n(100)));
        is(!BucketCost.canAdd(n(70), n(31), n(100)));
        is(!BucketCost.canAdd(n(101), n(0), n(100)));
        is(!BucketCost.canAdd(n(Long.MAX_VALUE), n(1), n(Long.MAX_VALUE)));
        is(BucketCost.canAdd(n(Long.MAX_VALUE), n(Long.MAX_VALUE), n(Long.MAX_VALUE).shiftLeft(1)));
        rejected(() -> BucketCost.canAdd(n(-1), n(0), n(0)));
        rejected(() -> BucketCost.estimate(n(0), n(-1), 0));
        rejected(() -> BucketCost.estimate(n(0), n(0), -1));
        System.out.println("PASS: minimum billing, storage rates, egress, cents, negative/overflow, storage limit");
    }
}
