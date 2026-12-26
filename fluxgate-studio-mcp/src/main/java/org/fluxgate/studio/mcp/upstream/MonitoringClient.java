package org.fluxgate.studio.mcp.upstream;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.fluxgate.studio.mcp.tool.Times;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The three monitoring calls of the Admin API. They are the overview of the rule sets, the traffic
 * over time and the ranking of the most rejected members. Every call sends its time range either as
 * a window code or as two times in epoch milliseconds, never as both. Of an answer only the fields
 * that a tool passes on are read. The masked key and the mask flag of a ranking row are never read,
 * so they cannot travel on.
 */
@Component
public final class MonitoringClient {

  private static final Logger log = LoggerFactory.getLogger(MonitoringClient.class);
  private static final long MILLIS_PER_SECOND = 1000;
  private static final int MOST_TREND_SLICES = 12;

  /** The form of a pseudonym. Anything else in its place could be the key of a member. */
  private static final Pattern FINGERPRINT = Pattern.compile("[a-z]{1,16}#[0-9a-f]{24,64}");

  private final AdminApiHttp http;

  public MonitoringClient(AdminApiHttp http) {
    this.http = http;
  }

  /**
   * The time range of one call in the form it is sent. It is either a window code or a start and an
   * end in epoch milliseconds. A range with both forms, or with only one of the two times, cannot
   * be made.
   */
  public record Range(String window, Long fromMillis, Long toMillis) {

    public Range {
      boolean relative =
          window != null && !window.isBlank() && fromMillis == null && toMillis == null;
      boolean absolute = window == null && fromMillis != null && toMillis != null;
      if (!relative && !absolute) {
        throw new IllegalArgumentException("A range is a window or two times, never both");
      }
    }

    /** A range of the length that the window code names. It ends when the Admin API answers. */
    public static Range ofWindow(String code) {
      return new Range(code, null, null);
    }

    /** A range between two points in time, both given in epoch milliseconds. */
    public static Range between(long fromMillis, long toMillis) {
      return new Range(null, fromMillis, toMillis);
    }
  }

  /**
   * What is read from the overview. The range is the one that the Admin API used. The slices tell
   * where the numbers of every trend lie and are null when no trend was asked for. The count tells
   * how many rule set rows the answer held, and the list holds the first of them, up to the number
   * that was asked for.
   */
  public record Overview(
      Instant from,
      Instant to,
      TrendSlices trendSlices,
      long total,
      long rejected,
      double rejectRate,
      int ruleSetCount,
      List<RuleSet> ruleSets) {

    public Overview {
      ruleSets = List.copyOf(ruleSets);
    }
  }

  /**
   * Where the slices of a trend lie. The Admin API does not report it, but it follows from the
   * range of the answer. A slice is one twelfth of the range in whole milliseconds and starts at a
   * multiple of its length. The newest slice holds the last millisecond of the range. A range below
   * twelve milliseconds has one slice for each of them.
   */
  public record TrendSlices(Instant start, long millis, int count) {

    private static TrendSlices of(Instant from, Instant to) {
      long span = to.toEpochMilli() - from.toEpochMilli();
      if (span < 1) {
        throw UpstreamJson.unexpected("to");
      }
      long millis = Math.max(1, span / MOST_TREND_SLICES);
      int count = (int) Math.min(MOST_TREND_SLICES, span);
      long last = to.toEpochMilli() - 1;
      long newest = last - Math.floorMod(last, millis);
      return new TrendSlices(Instant.ofEpochMilli(newest - (count - 1) * millis), millis, count);
    }
  }

  /**
   * One rule set of the overview. The id is kept as the Admin API sent it, because it is cleaned
   * when it is written into a result. The time is in the output form or null. The trend is null
   * when it was not asked for.
   */
  public record RuleSet(
      String ruleSetId,
      long total,
      long rejected,
      double rejectRate,
      String lastDecisionAt,
      List<Long> trend) {

    public RuleSet {
      trend = trend == null ? null : List.copyOf(trend);
    }
  }

  /**
   * What is read from the time series. The range is the one that the Admin API used. The two sums
   * run over every bucket of the answer.
   */
  public record Traffic(
      Instant from,
      Instant to,
      long bucketSeconds,
      List<Bucket> buckets,
      long allowed,
      long rejected) {

    public Traffic {
      buckets = List.copyOf(buckets);
    }
  }

  /** One bucket of the time series. The start is in the output form. */
  public record Bucket(String start, long allowed, long rejected) {}

  /**
   * What is read from the ranking. The count tells how many rows the answer held, and the list
   * holds the first of them, up to the limit.
   */
  public record Ranking(int rowCount, List<RejectedMember> entries) {

    public Ranking {
      entries = List.copyOf(entries);
    }
  }

  /**
   * One row of the ranking. The rule set id is kept as the Admin API sent it and can be null. The
   * fingerprint has the form of a pseudonym or is null. The time is in the output form.
   */
  public record RejectedMember(
      String ruleSetId, String fingerprint, long rejected, String lastRejectedAt) {}

  /**
   * Asks for the overview with the exchanged token of the caller as the bearer. Only the first rows
   * up to the given number are read, and their trend only when it is wanted.
   */
  public Fetched<Overview> overview(String token, Range range, int maxRows, boolean withTrend) {
    return http.send(ranged(AdminEndpoint.OVERVIEW, range), token)
        .map(root -> overview(root, maxRows, withTrend));
  }

  /** Asks for the time series of all rule sets, or of one rule set when an id is given. */
  public Fetched<Traffic> timeseries(String token, Range range, String ruleSetId) {
    return http.send(ranged(AdminEndpoint.TIMESERIES, range).query("ruleSetId", ruleSetId), token)
        .map(MonitoringClient::traffic);
  }

  /**
   * Asks for the ranking of the most rejected members, for all rule sets or for one rule set when
   * an id is given. One row more than the limit is asked for, because only its presence tells that
   * members are missing. Never more rows than the limit are read.
   */
  public Fetched<Ranking> topRejected(String token, Range range, int limit, String ruleSetId) {
    return http.send(
            ranged(AdminEndpoint.TOP_REJECTED, range)
                .query("limit", limit + 1)
                .query("ruleSetId", ruleSetId),
            token)
        .map(root -> ranking(root, limit));
  }

  // The range goes out in exactly one of its two forms.
  private static AdminApiHttp.Call ranged(AdminEndpoint endpoint, Range range) {
    AdminApiHttp.Call call = AdminApiHttp.call(endpoint);
    if (range.window() != null) {
      return call.query("window", range.window());
    }
    return call.query("from", range.fromMillis()).query("to", range.toMillis());
  }

  // The allow list of the overview. Every field that is not read here stays behind.
  private static Overview overview(JsonNode root, int maxRows, boolean withTrend) {
    JsonNode answer = UpstreamJson.rootObject(root, "overview");
    Instant from = time(answer, "from");
    Instant to = time(answer, "to");
    TrendSlices slices = withTrend ? TrendSlices.of(from, to) : null;
    JsonNode rows = UpstreamJson.array(answer, "ruleSets");
    List<RuleSet> shown = new ArrayList<>();
    for (JsonNode row : rows) {
      if (shown.size() >= maxRows) {
        break;
      }
      shown.add(
          new RuleSet(
              UpstreamJson.text(row, "ruleSetId"),
              UpstreamJson.integer(row, "total"),
              UpstreamJson.integer(row, "rejected"),
              UpstreamJson.number(row, "rejectRate"),
              UpstreamJson.optionalTimeOfEpochMillis(row, "lastDecisionAt"),
              withTrend ? trend(row, slices.count()) : null));
    }
    return new Overview(
        from,
        to,
        slices,
        UpstreamJson.integer(answer, "total"),
        UpstreamJson.integer(answer, "rejected"),
        UpstreamJson.number(answer, "rejectRate"),
        rows.size(),
        shown);
  }

  // One whole number for every slice, the rejected decisions in it.
  private static List<Long> trend(JsonNode row, int count) {
    List<Long> trend = UpstreamJson.integers(row, "trend");
    if (trend.size() != count) {
      throw UpstreamJson.unexpected("trend");
    }
    return trend;
  }

  // The allow list of the time series. The sums cover every bucket, however many are shown later.
  private static Traffic traffic(JsonNode root) {
    JsonNode answer = UpstreamJson.rootObject(root, "timeseries");
    long bucketMillis = UpstreamJson.integer(answer, "bucketMillis");
    if (bucketMillis <= 0 || bucketMillis % MILLIS_PER_SECOND != 0) {
      throw UpstreamJson.unexpected("bucketMillis");
    }
    List<Bucket> buckets = new ArrayList<>();
    long allowed = 0;
    long rejected = 0;
    for (JsonNode element : UpstreamJson.array(answer, "buckets")) {
      Bucket bucket =
          new Bucket(
              UpstreamJson.timeOfEpochMillis(element, "start"),
              UpstreamJson.integer(element, "allowed"),
              UpstreamJson.integer(element, "rejected"));
      buckets.add(bucket);
      try {
        allowed = Math.addExact(allowed, bucket.allowed());
        rejected = Math.addExact(rejected, bucket.rejected());
      } catch (ArithmeticException tooLarge) {
        throw UpstreamJson.unexpected("buckets");
      }
    }
    return new Traffic(
        time(answer, "from"),
        time(answer, "to"),
        bucketMillis / MILLIS_PER_SECOND,
        buckets,
        allowed,
        rejected);
  }

  // The allow list of the ranking. The masked key and the mask flag are not among the fields.
  private static Ranking ranking(JsonNode root, int maxRows) {
    JsonNode rows = UpstreamJson.rootArray(root, "ranking");
    List<RejectedMember> shown = new ArrayList<>();
    int withoutUsableFingerprint = 0;
    for (JsonNode row : rows) {
      if (shown.size() >= maxRows) {
        break;
      }
      String fingerprint = UpstreamJson.optionalText(row, "k");
      if (fingerprint != null && !FINGERPRINT.matcher(fingerprint).matches()) {
        fingerprint = null;
        withoutUsableFingerprint++;
      }
      shown.add(
          new RejectedMember(
              UpstreamJson.optionalText(row, "ruleSetId"),
              fingerprint,
              UpstreamJson.integer(row, "rejected"),
              UpstreamJson.timeOfEpochMillis(row, "lastRejectedAt")));
    }
    if (withoutUsableFingerprint > 0) {
      log.warn("{} rows of a ranking hold no usable fingerprint", withoutUsableFingerprint);
    }
    return new Ranking(rows.size(), shown);
  }

  // A time of the range. It is read in the checked output form and turned back into a time.
  private static Instant time(JsonNode parent, String field) {
    return Times.parseIso(UpstreamJson.timeOfEpochMillis(parent, field));
  }
}
