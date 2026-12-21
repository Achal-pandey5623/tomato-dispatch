package com.tomato.dispatch.order;

public interface OrderDispatchTrigger {
    void enqueueOrderForDispatch(String orderId, int attempt);
    void cancelPendingOffers(String orderId);
}
