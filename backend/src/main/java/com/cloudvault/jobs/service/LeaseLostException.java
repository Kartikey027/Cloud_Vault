package com.cloudvault.jobs.service;

import java.util.UUID;

/**
 * The job is no longer this worker's: its lease expired and another worker took it over. Whatever
 * the worker was doing must stop; it may not record an outcome for the job.
 */
public class LeaseLostException extends RuntimeException {

  public LeaseLostException(UUID jobId) {
    super("The lease on job " + jobId + " was lost.");
  }
}
