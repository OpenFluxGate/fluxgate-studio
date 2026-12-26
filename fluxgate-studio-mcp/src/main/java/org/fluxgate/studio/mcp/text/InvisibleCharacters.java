package org.fluxgate.studio.mcp.text;

import java.lang.Character.UnicodeScript;
import java.util.EnumSet;
import java.util.Set;

/**
 * Decides what becomes of the characters that show nothing. Text can be hidden with them, so they
 * stay only where a word or an emoji needs them.
 */
final class InvisibleCharacters {

  /** What becomes of one character of a text. */
  enum Fate {
    KEPT,
    SPACE,
    DROPPED
  }

  /** Stands for the character before the first one and after the last one. */
  static final int NONE = 0;

  private static final int NON_JOINER = 0x200C;
  private static final int JOINER = 0x200D;
  private static final int TEXT_STYLE = 0xFE0E;
  private static final int EMOJI_STYLE = 0xFE0F;
  private static final int KEYCAP = 0x20E3;
  private static final int HANGUL_FILLER = 0x3164;
  private static final int HALFWIDTH_HANGUL_FILLER = 0xFFA0;

  /** The scripts that spell words with the two joiners. */
  private static final Set<UnicodeScript> SCRIPTS_WITH_JOINERS =
      EnumSet.of(
          UnicodeScript.ARABIC,
          UnicodeScript.DEVANAGARI,
          UnicodeScript.BENGALI,
          UnicodeScript.GURMUKHI,
          UnicodeScript.GUJARATI,
          UnicodeScript.ORIYA,
          UnicodeScript.TAMIL,
          UnicodeScript.TELUGU,
          UnicodeScript.KANNADA,
          UnicodeScript.MALAYALAM,
          UnicodeScript.SINHALA);

  /**
   * First and last code point of what Unicode calls ignorable although the category does not tell,
   * and of the block that never holds characters.
   */
  private static final int[][] SHAPELESS = {
    {0x034F, 0x034F},
    {0x115F, 0x1160},
    {0x17B4, 0x17B5},
    {0x180B, 0x180F},
    {0x2065, 0x2065},
    {0xFDD0, 0xFDEF},
    {0xFE00, 0xFE0F},
    {0xFFF0, 0xFFF8},
    {0xE0000, 0xE0FFF}
  };

  private InvisibleCharacters() {}

  /** The fate of a character between the last one that was kept and the one that follows. */
  static Fate fate(int before, int codePoint, int after) {
    if (needed(before, codePoint, after)) {
      return Fate.KEPT;
    }
    if (separates(codePoint)) {
      return Fate.SPACE;
    }
    return shapeless(codePoint) ? Fate.DROPPED : Fate.KEPT;
  }

  private static boolean needed(int before, int codePoint, int after) {
    return switch (codePoint) {
      case TEXT_STYLE, EMOJI_STYLE ->
          Character.isExtendedPictographic(before) || startsKeycap(before, after);
      case JOINER -> betweenEmoji(before, after) || insideWord(before, after);
      case NON_JOINER -> insideWord(before, after);
      default -> false;
    };
  }

  // Unicode counts digits as emoji, so every other check asks for a pictograph.
  private static boolean startsKeycap(int before, int after) {
    return after == KEYCAP && Character.isEmoji(before);
  }

  private static boolean betweenEmoji(int before, int after) {
    return Character.isExtendedPictographic(after)
        && (Character.isExtendedPictographic(before)
            || Character.isEmojiModifier(before)
            || before == EMOJI_STYLE);
  }

  private static boolean insideWord(int before, int after) {
    UnicodeScript script = UnicodeScript.of(before);
    return SCRIPTS_WITH_JOINERS.contains(script)
        && script == UnicodeScript.of(after)
        && !separates(after);
  }

  // The two fillers look like a blank.
  private static boolean separates(int codePoint) {
    return switch (Character.getType(codePoint)) {
      case Character.CONTROL,
              Character.FORMAT,
              Character.LINE_SEPARATOR,
              Character.PARAGRAPH_SEPARATOR,
              Character.SURROGATE ->
          true;
      default -> codePoint == HANGUL_FILLER || codePoint == HALFWIDTH_HANGUL_FILLER;
    };
  }

  // The last two code points of every plane are never characters either.
  private static boolean shapeless(int codePoint) {
    for (int[] range : SHAPELESS) {
      if (codePoint >= range[0] && codePoint <= range[1]) {
        return true;
      }
    }
    return (codePoint & 0xFFFE) == 0xFFFE;
  }
}
