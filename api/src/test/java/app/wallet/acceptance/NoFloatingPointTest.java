// nexxo-fp: eb00adf5
package app.wallet.acceptance;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Money is never a float or double inside the ledger. */
class NoFloatingPointTest {
    private static final Set<String> FLOATING = Set.of("float", "double", "java.lang.Float", "java.lang.Double");

    private static final ArchCondition<JavaClass> NOT_USE_FLOATING_POINT =
            new ArchCondition<>("not use float or double") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                    type.getFields().forEach(f -> report(events, f.getFullName(), Stream.of(f.getRawType())));
                    type.getCodeUnits().forEach(m -> report(events, m.getFullName(),
                            Stream.concat(Stream.of(m.getRawReturnType()), m.getRawParameterTypes().stream())));
                    // Calls such as Double.parseDouble or new BigDecimal(double).
                    type.getCodeUnitCallsFromSelf().forEach(call -> report(events, call.getDescription(),
                            Stream.concat(Stream.of(call.getTarget().getRawReturnType()),
                                    call.getTarget().getRawParameterTypes().stream())));
                    type.getFieldAccessesFromSelf().forEach(access ->
                            report(events, access.getDescription(), Stream.of(access.getTarget().getRawType())));
                }

                private void report(ConditionEvents events, String where, Stream<JavaClass> types) {
                    if (types.anyMatch(t -> FLOATING.contains(t.getBaseComponentType().getName()))) {
                        events.add(SimpleConditionEvent.violated(where, "floating point in " + where));
                    }
                }
            };

    @Test
    void noFloatingPointInLedger() {
        JavaClasses ledger = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("app.wallet.ledger");

        classes().should(NOT_USE_FLOATING_POINT).check(ledger);
    }

    /** Checks the rule itself, so a green result above means something. */
    @Test
    void theRuleCatchesFloatingPoint() {
        for (Class<?> offender : List.of(DoubleField.class, FloatReturn.class, ParsesDouble.class)) {
            var classes = new ClassFileImporter().importClasses(offender);
            assertThatThrownBy(() -> classes().should(NOT_USE_FLOATING_POINT).check(classes))
                    .as(offender.getSimpleName())
                    .isInstanceOf(AssertionError.class);
        }
    }

    static class DoubleField {
        double balance;
    }

    static class FloatReturn {
        Float amount() {
            return null;
        }
    }

    static class ParsesDouble {
        long cents(String dollars) {
            return (long) (Double.parseDouble(dollars) * 100);
        }
    }
}
