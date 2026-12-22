package knotpay.settlement.application;

/** Something other than a transaction does not exist. The message names the kind, never the requested id. */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String kind) {
        super(kind + " not found.");
    }
}
