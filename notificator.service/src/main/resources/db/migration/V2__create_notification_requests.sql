CREATE TABLE notification_requests (
    request_id UUID PRIMARY KEY,
    payload_hash VARCHAR(64) NOT NULL,
    notification_id UUID UNIQUE REFERENCES notifications (id),
    request_status VARCHAR(16) NOT NULL
        CHECK (request_status IN ('RECEIVED', 'QUEUED', 'ACCEPTED', 'REJECTED', 'FAILED')),
    error_message VARCHAR(255),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
