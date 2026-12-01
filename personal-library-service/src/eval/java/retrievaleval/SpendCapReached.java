package retrievaleval;

/** Thrown before a call that could take the spend above {@code --max-spend-usd}; the cache keeps everything done so far. */
final class SpendCapReached extends RuntimeException {

    SpendCapReached(double cap, double spent, double next) {
        super(String.format(java.util.Locale.ROOT,
                "Spend cap reached: spent $%.4f, the next call could cost up to $%.4f, the cap is $%.2f. "
                        + "Raise --max-spend-usd and run again; everything paid for is cached.", spent, next, cap));
    }
}
