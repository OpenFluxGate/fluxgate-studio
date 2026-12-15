package org.fluxgate.studio.admin.repository;

/**
 * Decides which stored band an edited band updates. A band with an explicit label is matched by
 * that label. A band without one is matched by its window among the stored bands without a label.
 * The placeholder label default counts as no label, because the core converter writes it when a
 * label is absent. The band merge and the rule service share this rule so that both pick the same
 * stored band.
 */
public final class BandIdentity {

  private BandIdentity() {}

  /** True when the label names a band rather than leaving it unlabelled. */
  public static boolean hasExplicitLabel(String label) {
    return label != null && !label.isBlank() && !"default".equals(label);
  }

  /** True when the edited band and the stored band are the same band. */
  public static boolean sameBand(
      String label, Object windowSeconds, String storedLabel, Object storedWindowSeconds) {
    return hasExplicitLabel(label)
        ? label.equals(storedLabel)
        : !hasExplicitLabel(storedLabel) && sameWindow(windowSeconds, storedWindowSeconds);
  }

  /**
   * True when both windows hold the same number of seconds. Hand written documents may store the
   * window as a 32 bit integer or a double, which the core converter reads as the same value.
   */
  public static boolean sameWindow(Object windowSeconds, Object storedWindowSeconds) {
    return windowSeconds instanceof Number edited
        && storedWindowSeconds instanceof Number stored
        && edited.longValue() == stored.longValue();
  }
}
