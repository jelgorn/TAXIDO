package eu.taxido.backend.payments.domain;

public enum PaymentStatus {
    UNSETTLED, DEMO_AUTHORIZED, DEMO_SUCCEEDED, DEMO_REJECTED, UNKNOWN;
    public boolean permits(PaymentStatus next,String method,boolean authorized) {
        if(this==DEMO_SUCCEEDED || next==UNSETTLED)return false;
        if(next==DEMO_AUTHORIZED)return "CARD".equals(method) && !authorized;
        if(next==DEMO_SUCCEEDED)return "CASH".equals(method) || "CARD".equals(method) && authorized;
        return next==DEMO_REJECTED || next==UNKNOWN;
    }
}
