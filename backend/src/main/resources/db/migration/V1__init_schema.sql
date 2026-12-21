CREATE TABLE users (
    id VARCHAR(64) PRIMARY KEY,
    email VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(32) NOT NULL,
    name VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE restaurants (
    id VARCHAR(64) PRIMARY KEY,
    owner_user_id VARCHAR(64) NOT NULL REFERENCES users(id),
    name VARCHAR(255) NOT NULL,
    lat DOUBLE PRECISION NOT NULL,
    lng DOUBLE PRECISION NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_restaurants_owner ON restaurants(owner_user_id);

CREATE TABLE riders (
    id VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL UNIQUE REFERENCES users(id),
    name VARCHAR(255) NOT NULL,
    capacity INT NOT NULL,
    active_load INT NOT NULL DEFAULT 0,
    online BOOLEAN NOT NULL DEFAULT FALSE,
    last_lat DOUBLE PRECISION,
    last_lng DOUBLE PRECISION,
    last_seen_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT chk_rider_capacity CHECK (capacity >= 1),
    CONSTRAINT chk_rider_load CHECK (active_load >= 0 AND active_load <= capacity)
);
CREATE INDEX idx_riders_online_seen ON riders(online, last_seen_at);

CREATE TABLE orders (
    id VARCHAR(64) PRIMARY KEY,
    customer_id VARCHAR(64) NOT NULL REFERENCES users(id),
    restaurant_id VARCHAR(64) NOT NULL REFERENCES restaurants(id),
    assigned_rider_id VARCHAR(64) REFERENCES riders(id),
    status VARCHAR(32) NOT NULL,
    payment_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    total NUMERIC(12, 2) NOT NULL,
    paid_amount NUMERIC(12, 2),
    currency VARCHAR(8) NOT NULL DEFAULT 'INR',
    items_json TEXT,
    pickup_lat DOUBLE PRECISION NOT NULL,
    pickup_lng DOUBLE PRECISION NOT NULL,
    dropoff_lat DOUBLE PRECISION NOT NULL,
    dropoff_lng DOUBLE PRECISION NOT NULL,
    placed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    accepted_at TIMESTAMP WITH TIME ZONE,
    ready_at TIMESTAMP WITH TIME ZONE,
    picked_up_at TIMESTAMP WITH TIME ZONE,
    delivered_at TIMESTAMP WITH TIME ZONE,
    cancelled_at TIMESTAMP WITH TIME ZONE,
    delay_reason VARCHAR(64),
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_order_total_positive CHECK (total > 0)
);
CREATE INDEX idx_orders_status ON orders(status);
CREATE INDEX idx_orders_customer ON orders(customer_id);
CREATE INDEX idx_orders_restaurant ON orders(restaurant_id);
CREATE INDEX idx_orders_rider ON orders(assigned_rider_id);

CREATE TABLE order_events (
    id VARCHAR(64) PRIMARY KEY,
    order_id VARCHAR(64) NOT NULL REFERENCES orders(id),
    event_type VARCHAR(64) NOT NULL,
    from_status VARCHAR(32),
    to_status VARCHAR(32),
    actor_id VARCHAR(64),
    actor_role VARCHAR(32),
    payload_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_order_events_order ON order_events(order_id, created_at);

CREATE TABLE idempotency_keys (
    actor_id VARCHAR(64) NOT NULL,
    idem_key VARCHAR(255) NOT NULL,
    request_hash VARCHAR(128) NOT NULL,
    response_status INT NOT NULL,
    response_body TEXT NOT NULL,
    order_id VARCHAR(64),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (actor_id, idem_key)
);

CREATE TABLE payment_webhook_events (
    event_id VARCHAR(128) PRIMARY KEY,
    event_type VARCHAR(64) NOT NULL,
    order_id VARCHAR(64),
    amount NUMERIC(12, 2),
    raw_payload TEXT NOT NULL,
    processed_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_payment_webhook_order ON payment_webhook_events(order_id);

CREATE TABLE dispatch_offers (
    id VARCHAR(64) PRIMARY KEY,
    order_id VARCHAR(64) NOT NULL REFERENCES orders(id),
    rider_id VARCHAR(64) NOT NULL REFERENCES riders(id),
    status VARCHAR(32) NOT NULL,
    distance_km DOUBLE PRECISION NOT NULL,
    score DOUBLE PRECISION NOT NULL,
    batch_order BOOLEAN NOT NULL DEFAULT FALSE,
    offered_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    responded_at TIMESTAMP WITH TIME ZONE,
    accepted_order_guard VARCHAR(64),
    CONSTRAINT uq_dispatch_accepted_order UNIQUE (accepted_order_guard)
);
CREATE INDEX idx_offers_rider_status ON dispatch_offers(rider_id, status, expires_at);
CREATE INDEX idx_offers_order_status ON dispatch_offers(order_id, status);
CREATE INDEX idx_offers_status_expires ON dispatch_offers(status, expires_at);

CREATE TABLE dispatch_queue_jobs (
    id VARCHAR(64) PRIMARY KEY,
    order_id VARCHAR(64) NOT NULL REFERENCES orders(id),
    attempt INT NOT NULL DEFAULT 1,
    status VARCHAR(32) NOT NULL,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_dispatch_jobs_status ON dispatch_queue_jobs(status, available_at);
