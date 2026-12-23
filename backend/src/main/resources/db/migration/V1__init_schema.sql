-- Tomato Live Initial Normalized PostgreSQL Schema

CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(255) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(32) NOT NULL,
    full_name VARCHAR(150) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT chk_users_role CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'))
);

CREATE TABLE customers (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    phone VARCHAR(32),
    default_lat DOUBLE PRECISION,
    default_lng DOUBLE PRECISION,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_customers_user_id UNIQUE (user_id),
    CONSTRAINT fk_customers_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT chk_customers_lat CHECK (default_lat IS NULL OR (default_lat BETWEEN -90 AND 90)),
    CONSTRAINT chk_customers_lng CHECK (default_lng IS NULL OR (default_lng BETWEEN -180 AND 180))
);

CREATE TABLE restaurants (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    name VARCHAR(200) NOT NULL,
    lat DOUBLE PRECISION NOT NULL,
    lng DOUBLE PRECISION NOT NULL,
    address VARCHAR(500),
    is_open BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_restaurants_user_id UNIQUE (user_id),
    CONSTRAINT fk_restaurants_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT chk_restaurants_lat CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT chk_restaurants_lng CHECK (lng BETWEEN -180 AND 180)
);

CREATE TABLE riders (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    capacity INT NOT NULL,
    active_count INT NOT NULL DEFAULT 0,
    reserved_count INT NOT NULL DEFAULT 0,
    is_available BOOLEAN NOT NULL DEFAULT TRUE,
    last_known_lat DOUBLE PRECISION,
    last_known_lng DOUBLE PRECISION,
    last_seen_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_riders_user_id UNIQUE (user_id),
    CONSTRAINT fk_riders_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT chk_riders_capacity_positive CHECK (capacity > 0),
    CONSTRAINT chk_riders_active_non_negative CHECK (active_count >= 0),
    CONSTRAINT chk_riders_reserved_non_negative CHECK (reserved_count >= 0),
    CONSTRAINT chk_riders_capacity_bounds CHECK (active_count + reserved_count <= capacity),
    CONSTRAINT chk_riders_lat CHECK (last_known_lat IS NULL OR (last_known_lat BETWEEN -90 AND 90)),
    CONSTRAINT chk_riders_lng CHECK (last_known_lng IS NULL OR (last_known_lng BETWEEN -180 AND 180))
);

CREATE INDEX idx_riders_available_capacity ON riders (is_available, capacity, active_count, reserved_count);

CREATE TABLE orders (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    restaurant_id UUID NOT NULL,
    assigned_rider_id UUID,
    status VARCHAR(32) NOT NULL,
    payment_status VARCHAR(32) NOT NULL,
    dispatch_status VARCHAR(32) NOT NULL,
    total_amount NUMERIC(12, 2) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'INR',
    delivery_lat DOUBLE PRECISION NOT NULL,
    delivery_lng DOUBLE PRECISION NOT NULL,
    delivery_address VARCHAR(500),
    placed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paid_at TIMESTAMPTZ,
    accepted_at TIMESTAMPTZ,
    ready_at TIMESTAMPTZ,
    assigned_at TIMESTAMPTZ,
    picked_up_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ,
    cancelled_at TIMESTAMPTZ,
    cancellation_reason VARCHAR(500),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customers (id),
    CONSTRAINT fk_orders_restaurant FOREIGN KEY (restaurant_id) REFERENCES restaurants (id),
    CONSTRAINT fk_orders_rider FOREIGN KEY (assigned_rider_id) REFERENCES riders (id),
    CONSTRAINT chk_orders_status CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    CONSTRAINT chk_orders_payment_status CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED')),
    CONSTRAINT chk_orders_dispatch_status CHECK (dispatch_status IN ('NOT_STARTED', 'SEARCHING', 'OFFER_SENT', 'ASSIGNED', 'EXHAUSTED', 'CANCELLED')),
    CONSTRAINT chk_orders_total_positive CHECK (total_amount > 0),
    CONSTRAINT chk_orders_delivery_lat CHECK (delivery_lat BETWEEN -90 AND 90),
    CONSTRAINT chk_orders_delivery_lng CHECK (delivery_lng BETWEEN -180 AND 180)
);

CREATE INDEX idx_orders_customer ON orders (customer_id, created_at DESC);
CREATE INDEX idx_orders_restaurant_status ON orders (restaurant_id, status);
CREATE INDEX idx_orders_rider_status ON orders (assigned_rider_id, status);
CREATE INDEX idx_orders_status_dispatch ON orders (status, dispatch_status);

CREATE TABLE order_items (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    item_name VARCHAR(200) NOT NULL,
    quantity INT NOT NULL,
    unit_price NUMERIC(12, 2) NOT NULL,
    line_total NUMERIC(12, 2) NOT NULL,
    CONSTRAINT fk_order_items_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT chk_order_items_qty_positive CHECK (quantity > 0),
    CONSTRAINT chk_order_items_unit_price CHECK (unit_price >= 0),
    CONSTRAINT chk_order_items_line_total CHECK (line_total >= 0)
);

CREATE INDEX idx_order_items_order_id ON order_items (order_id);

CREATE TABLE order_status_history (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    from_status VARCHAR(32),
    to_status VARCHAR(32) NOT NULL,
    changed_by_user_id UUID,
    changed_by_role VARCHAR(32),
    reason VARCHAR(500),
    changed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_osh_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT fk_osh_user FOREIGN KEY (changed_by_user_id) REFERENCES users (id),
    CONSTRAINT chk_osh_from_status CHECK (from_status IS NULL OR from_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    CONSTRAINT chk_osh_to_status CHECK (to_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'))
);

CREATE INDEX idx_osh_order_changed_at ON order_status_history (order_id, changed_at ASC);

CREATE TABLE dispatch_offers (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    rider_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempt_number INT NOT NULL DEFAULT 1,
    distance_meters DOUBLE PRECISION,
    expires_at TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ,
    capacity_released BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_dispatch_offers_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT fk_dispatch_offers_rider FOREIGN KEY (rider_id) REFERENCES riders (id),
    CONSTRAINT chk_dispatch_offers_status CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'CANCELLED', 'REJECTED')),
    CONSTRAINT chk_dispatch_offers_attempt CHECK (attempt_number > 0)
);

CREATE UNIQUE INDEX uq_dispatch_offers_one_pending_per_order
    ON dispatch_offers (order_id)
    WHERE status = 'PENDING';

CREATE INDEX idx_dispatch_offers_pending_expires
    ON dispatch_offers (expires_at)
    WHERE status = 'PENDING';

CREATE INDEX idx_dispatch_offers_rider_pending
    ON dispatch_offers (rider_id, status, expires_at);

CREATE TABLE rider_assignments (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    rider_id UUID NOT NULL,
    offer_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    capacity_released BOOLEAN NOT NULL DEFAULT FALSE,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at TIMESTAMPTZ,
    released_at TIMESTAMPTZ,
    CONSTRAINT uq_rider_assignments_order UNIQUE (order_id),
    CONSTRAINT uq_rider_assignments_offer UNIQUE (offer_id),
    CONSTRAINT fk_rider_assignments_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT fk_rider_assignments_rider FOREIGN KEY (rider_id) REFERENCES riders (id),
    CONSTRAINT fk_rider_assignments_offer FOREIGN KEY (offer_id) REFERENCES dispatch_offers (id),
    CONSTRAINT chk_rider_assignments_status CHECK (status IN ('ACTIVE', 'COMPLETED', 'CANCELLED'))
);

CREATE INDEX idx_rider_assignments_rider_status ON rider_assignments (rider_id, status);

CREATE TABLE payments (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    amount NUMERIC(12, 2) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'INR',
    provider_event_id VARCHAR(128),
    paid_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_payments_order UNIQUE (order_id),
    CONSTRAINT fk_payments_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT chk_payments_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'REFUNDED')),
    CONSTRAINT chk_payments_amount_positive CHECK (amount > 0)
);

CREATE TABLE webhook_events (
    id UUID PRIMARY KEY,
    event_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    order_id UUID,
    amount NUMERIC(12, 2),
    payload_hash VARCHAR(64) NOT NULL,
    processing_status VARCHAR(32) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at TIMESTAMPTZ,
    CONSTRAINT uq_webhook_events_event_id UNIQUE (event_id),
    CONSTRAINT fk_webhook_events_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT chk_webhook_events_status CHECK (processing_status IN ('PROCESSED', 'IGNORED', 'FAILED'))
);

CREATE TABLE idempotency_keys (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    order_id UUID,
    response_status INT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_customer_key UNIQUE (customer_id, idempotency_key),
    CONSTRAINT fk_idempotency_customer FOREIGN KEY (customer_id) REFERENCES customers (id) ON DELETE CASCADE,
    CONSTRAINT fk_idempotency_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    retry_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at TIMESTAMPTZ,
    last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT chk_outbox_retry_non_negative CHECK (retry_count >= 0)
);

CREATE INDEX idx_outbox_pending
    ON outbox_events (status, next_attempt_at)
    WHERE status IN ('PENDING', 'FAILED');

CREATE TABLE support_logs (
    id UUID PRIMARY KEY,
    order_id UUID,
    customer_id UUID,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    used_llm BOOLEAN NOT NULL DEFAULT FALSE,
    delay_reason VARCHAR(64),
    tools_invoked TEXT,
    latency_ms BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_support_logs_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE SET NULL,
    CONSTRAINT fk_support_logs_customer FOREIGN KEY (customer_id) REFERENCES customers (id) ON DELETE SET NULL
);
