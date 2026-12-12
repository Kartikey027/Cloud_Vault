package com.cloudvault.jobs.service;

import com.cloudvault.jobs.domain.JobType;
import java.util.UUID;

/**
 * A job this worker holds the lease on. {@code leaseToken} is the fencing token: it changes with
 * every claim, and every later update of the job has to present it.
 */
public record JobClaim(UUID id, JobType type, int attempt, int maxAttempts, String leaseToken) {}
