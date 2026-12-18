package com.example.common.aigen;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InputSpecValidatorTests {
    @Test
    void arrayWidthIsBoundPerInput() {
        var head = new InputSpec.LineRule("1", List.of(new InputSpec.TokenRule("INT", 1L, 100L, "n", null)));
        var array = new InputSpec.LineRule("1", List.of(new InputSpec.TokenRule("INT", null, null, null, "n")));
        var spec = new InputSpec(List.of(head, array), 10, 100, List.of(), 2);
        for (int n : new int[]{5,1,6,4,7,1,5,6,5,3,1,4}) {
            assertThat(InputSpecValidator.validate(n + "\n" + "1 ".repeat(n) + "\n", spec)).isEmpty();
        }
        assertThat(InputSpecValidator.validate("5\n1 2 3 4", spec).getFirst().code()).isEqualTo("TOKEN_COUNT");
        assertThat(InputSpecValidator.validate("101\n1", spec)).isNotEmpty();
        assertThat(InputSpecValidator.validate("2\n1 x", spec)).isNotEmpty();
        assertThatThrownBy(() -> new InputSpec(List.of(array, head), 10, 100, List.of(), 2))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InputSpec(List.of(head, array), 10, 100, List.of(), 3))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private final InputSpec aPlusB = new InputSpec(
            List.of(new InputSpec.LineRule(
                    "1",
                    List.of(
                            new InputSpec.TokenRule("INT", -1_000_000_000L, 1_000_000_000L),
                            new InputSpec.TokenRule("INT", -1_000_000_000L, 1_000_000_000L)
                    )
            )),
            2,
            64,
            List.of()
    );

    @Test
    void acceptsInclusiveBoundsAndCollapsedWhitespace() {
        assertThat(InputSpecValidator.validate("-1000000000  1000000000\n", aPlusB)).isEmpty();
    }

    @Test
    void acceptsEmptyInputForNoStdinSpec() {
        InputSpec noStdin = new InputSpec(
                List.of(),
                0,
                0,
                List.of("This rule belongs to semantic validation")
        );

        assertThat(InputSpecValidator.validate("", noStdin)).isEmpty();
    }

    @Test
    void rejectsMissingInputEvenForNoStdinSpec() {
        InputSpec noStdin = new InputSpec(List.of(), 0, 0, List.of());

        assertThat(InputSpecValidator.validate(null, noStdin))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("INPUT_MISSING");
    }

    @Test
    void acceptsEmptyInputWhenAllStructuralRulesAreOptional() {
        InputSpec optionalLines = new InputSpec(
                List.of(new InputSpec.LineRule("*", List.of(
                        new InputSpec.TokenRule("INT", null, null)
                ))),
                null,
                null,
                List.of()
        );

        assertThat(InputSpecValidator.validate("", optionalLines)).isEmpty();
    }

    @Test
    void rejectsEmptyInputWhenAnExactlyOnceLineIsRequired() {
        assertThat(InputSpecValidator.validate("", aPlusB))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("EMPTY_INPUT");
    }

    @Test
    void rejectsEmptyInputWhenAOneOrMoreLineIsRequired() {
        InputSpec repeatedLines = new InputSpec(
                List.of(new InputSpec.LineRule("n", List.of(
                        new InputSpec.TokenRule("INT", null, null)
                ))),
                null,
                null,
                List.of()
        );

        assertThat(InputSpecValidator.validate("", repeatedLines))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("EMPTY_INPUT");
    }

    @Test
    void rejectsEveryNonEmptyRepresentationForNoStdinSpec() {
        InputSpec noStdin = new InputSpec(List.of(), null, null, List.of());

        for (String input : List.of("\n", "\r", "\r\n", " ", "0", "payload\n")) {
            assertThat(InputSpecValidator.validate(input, noStdin))
                    .as("non-empty no-stdin input %s", input.replace("\r", "\\r").replace("\n", "\\n"))
                    .extracting(InputSpecValidator.Violation::code)
                    .contains("LINE_COUNT");
        }
    }

    @Test
    void rejectsValueOutsideRange() {
        assertThat(InputSpecValidator.validate("1000000001 0\n", aPlusB))
                .extracting(InputSpecValidator.Violation::code)
                .contains("RANGE");
    }

    @Test
    void rejectsWrongTokenCount() {
        assertThat(InputSpecValidator.validate("1\n", aPlusB))
                .extracting(InputSpecValidator.Violation::code)
                .contains("TOKEN_COUNT");
    }

    @Test
    void rejectsWrongLineCount() {
        assertThat(InputSpecValidator.validate("1 2\n3 4\n", aPlusB))
                .extracting(InputSpecValidator.Violation::code)
                .contains("LINE_COUNT");
    }

    @Test
    void rejectsWrongTokenType() {
        assertThat(InputSpecValidator.validate("one 2\n", aPlusB))
                .extracting(InputSpecValidator.Violation::code)
                .contains("TYPE");
    }

    @Test
    void supportsOneOrMoreRepeatedLinesAndARequiredSuffix() {
        InputSpec repeated = new InputSpec(
                List.of(
                        new InputSpec.LineRule("1", List.of(
                                new InputSpec.TokenRule("INT", 1L, 10L)
                        )),
                        new InputSpec.LineRule("n", List.of(
                                new InputSpec.TokenRule("LONG", -2L, 2L)
                        )),
                        new InputSpec.LineRule("1", List.of(
                                new InputSpec.TokenRule("STRING", 3L, 3L)
                        ))
                ),
                null,
                null,
                List.of()
        );

        assertThat(InputSpecValidator.validate("3\n-2\n0\n2\nend\n", repeated)).isEmpty();
        assertThat(InputSpecValidator.validate("3\nend\n", repeated))
                .extracting(InputSpecValidator.Violation::code)
                .contains("LINE_COUNT");
    }

    @Test
    void supportsZeroOrMoreRepeatedLines() {
        InputSpec repeated = new InputSpec(
                List.of(
                        new InputSpec.LineRule("1", List.of(
                                new InputSpec.TokenRule("INT", null, null)
                        )),
                        new InputSpec.LineRule("*", List.of(
                                new InputSpec.TokenRule("LONG", null, null)
                        )),
                        new InputSpec.LineRule("1", List.of(
                                new InputSpec.TokenRule("STRING", 3L, 3L)
                        ))
                ),
                null,
                null,
                List.of()
        );

        assertThat(InputSpecValidator.validate("1\nend\n", repeated)).isEmpty();
        assertThat(InputSpecValidator.validate("1\n-9\n0\n9\nend\n", repeated)).isEmpty();
    }

    @Test
    void partitionsAdjacentRepeatsUsingTheirTokenRules() {
        InputSpec repeated = new InputSpec(
                List.of(
                        new InputSpec.LineRule("*", List.of(
                                new InputSpec.TokenRule("LONG", null, null)
                        )),
                        new InputSpec.LineRule("n", List.of(
                                new InputSpec.TokenRule("STRING", 1L, null)
                        )),
                        new InputSpec.LineRule("1", List.of(
                                new InputSpec.TokenRule("STRING", 1L, null)
                        ))
                ),
                null,
                null,
                List.of()
        );

        assertThat(InputSpecValidator.validate("alpha\nbeta\nomega\n", repeated)).isEmpty();
    }

    @Test
    void acceptsLongExtremesAndRejectsOverflow() {
        InputSpec longPair = oneLine(
                new InputSpec.TokenRule("LONG", Long.MIN_VALUE, Long.MAX_VALUE),
                new InputSpec.TokenRule("LONG", Long.MIN_VALUE, Long.MAX_VALUE)
        );

        assertThat(InputSpecValidator.validate(
                Long.MIN_VALUE + " " + Long.MAX_VALUE + "\n",
                longPair
        )).isEmpty();
        assertThat(InputSpecValidator.validate("-9223372036854775809 0\n", longPair))
                .extracting(InputSpecValidator.Violation::code)
                .contains("TYPE");
        assertThat(InputSpecValidator.validate("0 9223372036854775808\n", longPair))
                .extracting(InputSpecValidator.Violation::code)
                .contains("TYPE");
    }

    @Test
    void enforcesIndependentLowerAndUpperLongBounds() {
        InputSpec bounded = oneLine(
                new InputSpec.TokenRule("LONG", 0L, null),
                new InputSpec.TokenRule("LONG", null, 0L)
        );

        assertThat(InputSpecValidator.validate("0 0\n", bounded)).isEmpty();
        assertThat(InputSpecValidator.validate("-1 1\n", bounded))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("RANGE", "RANGE");
    }

    @Test
    void validatesFiniteDecimalFloatsAtInclusiveBounds() {
        InputSpec floats = oneLine(
                new InputSpec.TokenRule("FLOAT", -1L, 1L),
                new InputSpec.TokenRule("FLOAT", -1L, 1L),
                new InputSpec.TokenRule("FLOAT", -1L, 1L)
        );

        assertThat(InputSpecValidator.validate("-1 0.125 1e0\n", floats)).isEmpty();
        assertThat(InputSpecValidator.validate("0 0 1.0000000000000000001\n", floats))
                .extracting(InputSpecValidator.Violation::code)
                .contains("RANGE");
    }

    @Test
    void rejectsNonFiniteAndMalformedFloats() {
        InputSpec floatSpec = oneLine(new InputSpec.TokenRule("FLOAT", null, null));

        assertThat(InputSpecValidator.validate("NaN\n", floatSpec))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("TYPE");
        assertThat(InputSpecValidator.validate("Infinity\n", floatSpec))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("TYPE");
        assertThat(InputSpecValidator.validate("1e309\n", floatSpec))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("TYPE");
    }

    @Test
    void measuresStringBoundsInUnicodeCodePoints() {
        InputSpec strings = oneLine(new InputSpec.TokenRule("STRING", 1L, 2L));

        assertThat(InputSpecValidator.validate("\uD83D\uDE00a\n", strings)).isEmpty();
        assertThat(InputSpecValidator.validate("\uD83D\uDE00ab\n", strings))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("RANGE");
    }

    @Test
    void enforcesUtf8ByteLimitAtTheExactBoundary() {
        InputSpec exact = new InputSpec(
                List.of(new InputSpec.LineRule("1", List.of(
                        new InputSpec.TokenRule("STRING", 1L, 1L)
                ))),
                1,
                3,
                List.of()
        );
        InputSpec tooSmall = new InputSpec(exact.lines(), 1, 2, List.of());

        assertThat(InputSpecValidator.validate("\u00E9\n", exact)).isEmpty();
        assertThat(InputSpecValidator.validate("\u00E9\n", tooSmall))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("MAX_BYTES");
    }

    @Test
    void rejectsUnpairedSurrogateAsInvalidUtf8() {
        InputSpec strings = oneLine(new InputSpec.TokenRule("STRING", null, null));

        assertThat(InputSpecValidator.validate("\uD800\n", strings))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("INVALID_UTF8");
    }

    @Test
    void enforcesTotalTokenLimitAtTheExactBoundary() {
        InputSpec exact = new InputSpec(
                List.of(new InputSpec.LineRule("*", List.of(
                        new InputSpec.TokenRule("STRING", 1L, null)
                ))),
                2,
                null,
                List.of()
        );

        assertThat(InputSpecValidator.validate("a\nb\n", exact)).isEmpty();
        assertThat(InputSpecValidator.validate("a\nb\nc\n", exact))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("MAX_TOTAL_TOKENS");
    }

    @Test
    void acceptsOneTerminatingNewlineForEverySupportedConvention() {
        assertThat(InputSpecValidator.validate("1 2\n", aPlusB)).isEmpty();
        assertThat(InputSpecValidator.validate("1 2\r\n", aPlusB)).isEmpty();
        assertThat(InputSpecValidator.validate("1 2\r", aPlusB)).isEmpty();
    }

    @Test
    void preservesAdditionalTrailingBlankLines() {
        assertThat(InputSpecValidator.validate("1 2\n\n", aPlusB))
                .extracting(InputSpecValidator.Violation::code)
                .containsExactly("LINE_COUNT");
    }

    @Test
    void doesNotTreatSemanticRulesAsDeterministicallyVerified() {
        InputSpec semantic = new InputSpec(
                aPlusB.lines(),
                aPlusB.maxTotalTokens(),
                aPlusB.maxBytes(),
                List.of("The two values must be coprime")
        );

        assertThat(InputSpecValidator.validate("6 9\n", semantic)).isEmpty();
    }

    @Test
    void rejectsOversizedInputSpecStructure() {
        List<InputSpec.LineRule> tooManyLines = IntStream.range(0, InputSpec.MAX_LINES + 1)
                .mapToObj(index -> new InputSpec.LineRule("1", List.of()))
                .toList();
        assertThatThrownBy(() -> new InputSpec(tooManyLines, null, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line rules");

        List<InputSpec.TokenRule> tooManyTokens = IntStream.range(0, InputSpec.MAX_TOKENS_PER_LINE + 1)
                .mapToObj(index -> new InputSpec.TokenRule("STRING", null, null))
                .toList();
        assertThatThrownBy(() -> new InputSpec(
                List.of(new InputSpec.LineRule("1", tooManyTokens)),
                null,
                null,
                List.of()
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tokens");

        List<String> tooManySemanticRules = IntStream.range(0, InputSpec.MAX_SEMANTIC_RULES + 1)
                .mapToObj(index -> "rule " + index)
                .toList();
        assertThatThrownBy(() -> new InputSpec(List.of(), null, null, tooManySemanticRules))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("semantic rules");
    }

    private static InputSpec oneLine(InputSpec.TokenRule... tokens) {
        return new InputSpec(
                List.of(new InputSpec.LineRule("1", List.of(tokens))),
                null,
                null,
                List.of()
        );
    }
}
