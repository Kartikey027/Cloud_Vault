package com.cloudvault;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class CloudVaultApplication {

  public static void main(String[] args) {
    SpringApplication.run(CloudVaultApplication.class, args);
  }
}
