package com.cloudvault.jobs.handler;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.ChecksumExtractionService;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Checksum and metadata extraction for the versions whose client declared no checksum. */
@Component
public class ChecksumExtractHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(ChecksumExtractHandler.class);

  private final ChecksumExtractionService extraction;

  public ChecksumExtractHandler(ChecksumExtractionService extraction) {
    this.extraction = extraction;
  }

  @Override
  public JobType type() {
    return JobType.CHECKSUM_EXTRACT;
  }

  @Override
  public void run(JobContext context) {
    int extracted = extraction.extract(context);
    log.info("Checksum extraction measured {} version(s)", extracted);
  }
}
