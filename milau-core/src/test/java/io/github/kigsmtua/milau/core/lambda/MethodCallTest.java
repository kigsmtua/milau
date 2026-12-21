package io.github.kigsmtua.milau.core.lambda;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class MethodCallTest {

    private final JsonMapper jsonMapper = new JacksonJsonMapper();

    @Test
    void writesAndReadsTheArgs() {
        var call = new MethodCall("com.acme.Mailer", "send", List.of("long", "java.lang.String[]", "java.util.List"),
                List.of("long", "java.lang.String[]", "java.util.List"),
                List.of("12345678901234567890", "[\"a\",null]", "[{\"x\":0.10}]"));

        String args = call.toArgs(jsonMapper);

        assertThat(args).isEqualTo("{\"handler\":\"com.acme.Mailer#send(long,java.lang.String[],java.util.List)\","
                + "\"argumentTypes\":[\"long\",\"java.lang.String[]\",\"java.util.List\"],"
                + "\"arguments\":[12345678901234567890,[\"a\",null],[{\"x\":0.10}]]}");
        assertThat(MethodCall.fromArgs(args, jsonMapper)).isEqualTo(call);
    }

    @Test
    void readsEachArgumentAsStoredEvenWithAMapperThatReadsFractionsAsDoubles() {
        JsonMapper plainJackson = new JacksonJsonMapper(tools.jackson.databind.json.JsonMapper.builder().build());
        String args = "{ \"arguments\" : [ 12345678901234567890.123 , {\"amount\": 0.1000000000000000055511151231257827,"
                + " \"note\": \"a ] \\\" , }\"}, [1, [2.50]], null ],"
                + " \"handler\": \"com.acme.Ledger#post(java.math.BigDecimal,java.lang.Object,java.util.List,java.lang.String)\","
                + " \"argumentTypes\": [\"java.math.BigDecimal\", \"com.acme.Entry\", \"java.util.List\", \"java.lang.String\"] }";

        MethodCall call = MethodCall.fromArgs(args, plainJackson);

        assertThat(call.arguments()).containsExactly("12345678901234567890.123",
                "{\"amount\": 0.1000000000000000055511151231257827, \"note\": \"a ] \\\" , }\"}",
                "[1, [2.50]]", "null");
        assertThat(plainJackson.fromJson(call.arguments().get(0), java.math.BigDecimal.class))
                .isEqualByComparingTo("12345678901234567890.123");
    }

    @Test
    void handlerNamesClassMethodAndParameterTypes() {
        var call = MethodCall.parse("com.acme.Outer$Inner#run()", List.of(), List.of());

        assertThat(call.className()).isEqualTo("com.acme.Outer$Inner");
        assertThat(call.methodName()).isEqualTo("run");
        assertThat(call.parameterTypes()).isEmpty();
        assertThat(call.handler()).isEqualTo("com.acme.Outer$Inner#run()");
        assertThat(call.displayName()).isEqualTo("Outer$Inner.run");
        assertThat(MethodCall.parse("Top#go(int)", List.of("int"), List.of("1")).displayName()).isEqualTo("Top.go");
    }

    @Test
    void displayNameIsCutToTheJobNameLimit() {
        String longName = "m".repeat(300);

        assertThat(new MethodCall("a.B", longName, List.of(), List.of(), List.of()).displayName()).hasSize(256);
    }

    @Test
    void rejectsMalformedCalls() {
        assertThatThrownBy(() -> MethodCall.parse("com.acme.Mailer.send(int)", List.of("int"), List.of("1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("handler must look like");
        assertThatThrownBy(() -> MethodCall.parse("com.acme.Mailer#send(int)", List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("the method takes 1 arguments");
        assertThatThrownBy(() -> new MethodCall("com..Mailer", "send", List.of(), List.of(), List.of()))
                .hasMessageContaining("not a binary class name");
        assertThatThrownBy(() -> new MethodCall("com.acme.Mailer", "<init>", List.of(), List.of(), List.of()))
                .hasMessageContaining("not a method name");
        assertThatThrownBy(() -> new MethodCall("a.B", "m", List.of("int[)"), List.of("int"), List.of("1")))
                .hasMessageContaining("not a parameter type");
        assertThatThrownBy(() -> new MethodCall("a.B", "m", List.of("int"), List.of("int"), List.of(" ")))
                .hasMessageContaining("an argument must be JSON text");
    }

    @Test
    void rejectsArgsThatAreNotACall() {
        assertThatThrownBy(() -> MethodCall.fromArgs("[]", jsonMapper))
                .hasMessageContaining("must be a JSON object");
        assertThatThrownBy(() -> MethodCall.fromArgs("{\"argumentTypes\":[],\"arguments\":[]}", jsonMapper))
                .hasMessageContaining("need a string \"handler\"");
        assertThatThrownBy(() -> MethodCall.fromArgs("{\"handler\":\"a.B#m()\",\"arguments\":[]}", jsonMapper))
                .hasMessageContaining("need an array \"argumentTypes\"");
        assertThatThrownBy(() -> MethodCall.fromArgs("{\"handler\":\"a.B#m()\",\"argumentTypes\":[]}", jsonMapper))
                .hasMessageContaining("need an array \"arguments\"");
        assertThatThrownBy(() -> MethodCall.fromArgs("{\"handler\":\"a.B#m(int)\",\"argumentTypes\":[1],"
                + "\"arguments\":[1]}", jsonMapper))
                .hasMessageContaining("\"argumentTypes\" must hold strings");
        assertThatThrownBy(() -> MethodCall.fromArgs("{", jsonMapper))
                .hasMessageContaining("not valid JSON");
    }
}
