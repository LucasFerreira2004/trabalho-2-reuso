package com.reusable.notificator.service.notification.infrastructure.persistence;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

interface NotificationRequestRepository extends JpaRepository<NotificationRequest, UUID> {

	@Modifying
	@Query(value = """
			INSERT INTO notification_requests (request_id, payload_hash, request_status)
			VALUES (:id, :hash, 'RECEIVED') ON CONFLICT (request_id) DO NOTHING
			""", nativeQuery = true)
	void insertIfAbsent(UUID id, String hash);

	@Query("""
			select r from NotificationRequest r left join fetch r.notification
			where r.requestId = :id
			""")
	Optional<NotificationRequest> findWithNotification(UUID id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from NotificationRequest r where r.requestId = :id")
	Optional<NotificationRequest> findForUpdate(UUID id);

	@Modifying
	@Transactional
	@Query("""
			update NotificationRequest r set r.requestStatus = QUEUED
			where r.requestId = :id and r.requestStatus = RECEIVED
			""")
	void markQueued(UUID id);

	@Modifying
	@Transactional
	@Query("""
			update NotificationRequest r set r.requestStatus = ACCEPTED, r.errorMessage = null
			where r.requestId = :id and r.requestStatus in (QUEUED, FAILED)
			""")
	void markAccepted(UUID id);

	@Modifying
	@Transactional
	@Query("""
			update NotificationRequest r set r.requestStatus = REJECTED, r.errorMessage = :reason
			where r.requestId = :id and r.requestStatus = QUEUED and r.notification is null
			""")
	int markRejected(UUID id, String reason);

	@Modifying
	@Transactional
	@Query("""
			update NotificationRequest r set r.requestStatus = FAILED, r.errorMessage = :reason
			where r.requestId = :id and r.requestStatus in (RECEIVED, QUEUED)
			and (r.notification is null or exists (
				select 1 from Notification n where n = r.notification and n.status = PENDING
			))
			""")
	int markFailed(UUID id, String reason);
}
