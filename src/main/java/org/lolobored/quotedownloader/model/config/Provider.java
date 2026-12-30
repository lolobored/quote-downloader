package org.lolobored.quotedownloader.model.config;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;

@Data
public class Provider {
  private String name;
  private String username;
  private String password;
  private String connectionUrl;

  /** Timeout in seconds for WebDriver waits. Higher default to allow time for MFA flows. */
  private int waitTime = 120;

  private List<Fund> funds = new ArrayList<>();

  /** If set, credentials are fetched from Bitwarden instead of the fields above. */
  private String bitwardenItemName;

  private boolean enabled = true;

  /**
   * Sender of the provider's OTP SMS as shown in the macOS Messages app (e.g. {@code GE-LIFE}).
   * Used with {@code --otp-messages} to read the code automatically.
   */
  private String otpSender;

  /**
   * Text the OTP SMS contains (case-insensitive), e.g. {@code one-time security code}. Set it when
   * other messages share {@link #otpSender}, such as Singapore's {@code Likely-SCAM} label.
   */
  private String otpKeyword;
}
