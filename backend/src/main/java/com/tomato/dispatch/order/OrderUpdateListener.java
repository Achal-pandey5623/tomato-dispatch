package com.tomato.dispatch.order;

public interface OrderUpdateListener {
    void onOrderUpdated(OrderDtos.OrderResponse order, String eventType);
}
