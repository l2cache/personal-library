package retrievaleval;

/** The spend cap. A call is reserved at its worst-case price before it is made, so the cap is never exceeded. */
final class Budget {

    private final double cap;
    private double spent;
    private double inFlight;
    private boolean stopped;

    /** @param cap USD; 0 or less means no cap */
    Budget(double cap) {
        this.cap = cap;
    }

    synchronized void reserve(double worstCase) {
        if (cap > 0 && (stopped || spent + inFlight + worstCase > cap)) {
            stopped = true;
            throw new SpendCapReached(cap, spent + inFlight, worstCase);
        }
        inFlight += worstCase;
    }

    /** Settles a reservation with the real price. */
    synchronized void settle(double worstCase, double actual) {
        inFlight = Math.max(0, inFlight - worstCase);
        spent += actual;
    }

    synchronized void release(double worstCase) {
        inFlight = Math.max(0, inFlight - worstCase);
    }

    synchronized double spent() {
        return spent;
    }

    synchronized boolean stopped() {
        return stopped;
    }

    double cap() {
        return cap;
    }
}
