create table outbox_events (
        id BIGINT AUTO_INCREMENT PRIMARY KEY,
        aggregate_type VARCHAR(50) NOT NULL,
        aggregate_id BIGINT NOT NULL,
        payload TEXT NOT NULL,
                      status VARCHAR(20)  DEFAULT 'PENDING' NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );
CREATE INDEX idx_outbox_status_created on outbox_events(status,created_at);