package io.github.kigsmtua.milau.core.lambda;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapperException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A call of a JVM method, stored as data: what a lambda job runs. It is the job's {@code args} for jobs
 * of type {@value #JOB_TYPE}:
 *
 * <pre>{@code
 * {
 *   "handler": "com.acme.Mailer#sendWelcome(long,java.lang.String)",
 *   "argumentTypes": ["long", "java.lang.String"],
 *   "arguments": [42, "en-GB"]
 * }
 * }</pre>
 *
 * <p>{@code handler} names the method: its class, its name and its parameter types. Each argument is
 * the JSON its value was written as, and is read back as the matching {@code argumentTypes} entry: the
 * parameter's own type, or the argument's class when the parameter type alone would lose it, such as
 * a record passed for an {@code Object} or type-variable parameter. Type names are as
 * {@link Class#getTypeName()} gives them: {@code long}, {@code java.lang.String},
 * {@code com.acme.Outer$Inner}, {@code int[]}.
 *
 * @param className the binary name of the class the method is called through
 * @param methodName the method's name
 * @param parameterTypes the method's parameter types, which pick the overload
 * @param argumentTypes the type each argument is read back as
 * @param arguments each argument as JSON text
 */
public record MethodCall(
        String className,
        String methodName,
        List<String> parameterTypes,
        List<String> argumentTypes,
        List<String> arguments) {

    /**
     * The job type of lambda jobs. It names no handler: a background job server runs these jobs by
     * calling the method their args name, so the type is reserved and no {@code @JobType} may use it.
     */
    public static final String JOB_TYPE = "jvm:method";

    /** Characters that cannot appear in a JVM class or method name, or that the handler syntax uses. */
    private static final String FORBIDDEN = ".;[/<>()#, ";

    /** Validates every name and makes defensive copies. */
    public MethodCall {
        requireClassName(className, "className");
        requireMethodName(methodName);
        parameterTypes = List.copyOf(parameterTypes);
        argumentTypes = List.copyOf(argumentTypes);
        arguments = List.copyOf(arguments);
        parameterTypes.forEach(type -> requireTypeName(type, "parameter type"));
        argumentTypes.forEach(type -> requireTypeName(type, "argument type"));
        if (argumentTypes.size() != parameterTypes.size() || arguments.size() != parameterTypes.size()) {
            throw new IllegalArgumentException("the method takes " + parameterTypes.size()
                    + " arguments, but the call has " + arguments.size() + " arguments and "
                    + argumentTypes.size() + " argument types");
        }
        for (String argument : arguments) {
            Objects.requireNonNull(argument, "argument");
            if (argument.isBlank()) {
                throw new IllegalArgumentException("an argument must be JSON text, not blank");
            }
        }
    }

    /**
     * Returns the method, as {@code com.acme.Mailer#sendWelcome(long,java.lang.String)}.
     *
     * @return the class, method name and parameter types
     */
    public String handler() {
        return className + "#" + methodName + "(" + String.join(",", parameterTypes) + ")";
    }

    /**
     * Returns a short name for people, such as {@code Mailer.sendWelcome}: the default job name.
     *
     * @return the class's simple binary name and the method name
     */
    public String displayName() {
        String simple = className.substring(className.lastIndexOf('.') + 1);
        String name = simple + "." + methodName;
        int limit = JobConstraints.MAX_NAME_LENGTH;
        return name.codePointCount(0, name.length()) <= limit
                ? name
                : name.substring(0, name.offsetByCodePoints(0, limit));
    }

    /**
     * Writes the call as a job's {@code args}: a JSON object of {@code handler},
     * {@code argumentTypes} and {@code arguments}.
     *
     * @param jsonMapper writes the strings
     * @return the text of a JSON object
     */
    public String toArgs(JsonMapper jsonMapper) {
        Objects.requireNonNull(jsonMapper, "jsonMapper");
        return "{\"handler\":" + jsonMapper.toJson(handler())
                + ",\"argumentTypes\":" + jsonMapper.toJson(argumentTypes)
                + ",\"arguments\":[" + String.join(",", arguments) + "]}";
    }

    /**
     * Reads a call from a job's {@code args}.
     *
     * @param args the text of the JSON object {@link #toArgs} writes
     * @param jsonMapper reads it
     * @return the call
     * @throws IllegalArgumentException if {@code args} is not a valid method call
     */
    public static MethodCall fromArgs(String args, JsonMapper jsonMapper) {
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(jsonMapper, "jsonMapper");
        Object parsed;
        try {
            parsed = jsonMapper.fromJson(args, Object.class);
        } catch (JsonMapperException e) {
            throw new IllegalArgumentException("the args of a " + JOB_TYPE + " job are not valid JSON", e);
        }
        if (!(parsed instanceof Map<?, ?> members)) {
            throw new IllegalArgumentException("the args of a " + JOB_TYPE + " job must be a JSON object");
        }
        if (!(members.get("handler") instanceof String handler)) {
            throw new IllegalArgumentException("the args of a " + JOB_TYPE + " job need a string \"handler\"");
        }
        List<String> argumentTypes = new ArrayList<>();
        if (!(members.get("argumentTypes") instanceof List<?> types)) {
            throw new IllegalArgumentException(
                    "the args of a " + JOB_TYPE + " job need an array \"argumentTypes\"");
        }
        for (Object type : types) {
            if (!(type instanceof String name)) {
                throw new IllegalArgumentException("\"argumentTypes\" must hold strings, got " + type);
            }
            argumentTypes.add(name);
        }
        if (!(members.get("arguments") instanceof List<?>)) {
            throw new IllegalArgumentException("the args of a " + JOB_TYPE + " job need an array \"arguments\"");
        }
        return parse(handler, argumentTypes, argumentTexts(args, jsonMapper));
    }

    private static List<String> argumentTexts(String json, JsonMapper jsonMapper) {
        List<String> arguments = List.of();
        int i = skipSpace(json, json.indexOf('{') + 1);
        while (json.charAt(i) != '}') {
            int keyEnd = skipValue(json, i);
            String key = jsonMapper.fromJson(json.substring(i, keyEnd), String.class);
            int valueStart = skipSpace(json, skipSpace(json, keyEnd) + 1);
            if (key.equals("arguments")) {
                arguments = elementTexts(json, valueStart);
            }
            i = skipSpace(json, skipValue(json, valueStart));
            if (json.charAt(i) == ',') {
                i = skipSpace(json, i + 1);
            }
        }
        return arguments;
    }

    private static List<String> elementTexts(String json, int arrayStart) {
        List<String> elements = new ArrayList<>();
        int i = skipSpace(json, arrayStart + 1);
        while (json.charAt(i) != ']') {
            int end = skipValue(json, i);
            elements.add(json.substring(i, end));
            i = skipSpace(json, end);
            if (json.charAt(i) == ',') {
                i = skipSpace(json, i + 1);
            }
        }
        return elements;
    }

    private static int skipValue(String json, int start) {
        char first = json.charAt(start);
        if (first == '"') {
            return skipString(json, start);
        }
        int i = start;
        if (first != '{' && first != '[') {
            while (i < json.length() && ",]} \t\n\r".indexOf(json.charAt(i)) < 0) {
                i++;
            }
            return i;
        }
        int depth = 0;
        do {
            char c = json.charAt(i);
            if (c == '"') {
                i = skipString(json, i);
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            }
            i++;
        } while (depth > 0);
        return i;
    }

    private static int skipString(String json, int quote) {
        int i = quote + 1;
        while (json.charAt(i) != '"') {
            i += json.charAt(i) == '\\' ? 2 : 1;
        }
        return i + 1;
    }

    private static int skipSpace(String json, int start) {
        int i = start;
        while (i < json.length() && " \t\n\r".indexOf(json.charAt(i)) >= 0) {
            i++;
        }
        return i;
    }

    /**
     * Builds a call from a handler string such as {@code com.acme.Mailer#sendWelcome(long)}.
     *
     * @param handler the class, method name and parameter types
     * @param argumentTypes the type each argument is read back as
     * @param arguments each argument as JSON text
     * @return the call
     * @throws IllegalArgumentException if the handler string is malformed
     */
    public static MethodCall parse(String handler, List<String> argumentTypes, List<String> arguments) {
        Objects.requireNonNull(handler, "handler");
        int hash = handler.indexOf('#');
        int open = handler.indexOf('(', hash + 1);
        if (hash < 1 || open < 0 || !handler.endsWith(")")) {
            throw new IllegalArgumentException(
                    "handler must look like com.acme.Service#method(long,java.lang.String): '" + handler + "'");
        }
        String parameters = handler.substring(open + 1, handler.length() - 1);
        List<String> parameterTypes = parameters.isEmpty() ? List.of() : List.of(parameters.split(",", -1));
        return new MethodCall(handler.substring(0, hash), handler.substring(hash + 1, open), parameterTypes,
                argumentTypes, arguments);
    }

    private static void requireMethodName(String name) {
        Objects.requireNonNull(name, "methodName");
        if (name.isEmpty() || name.chars().anyMatch(c -> FORBIDDEN.indexOf(c) >= 0 || Character.isISOControl(c))) {
            throw new IllegalArgumentException("not a method name: '" + name + "'");
        }
    }

    private static void requireClassName(String name, String what) {
        Objects.requireNonNull(name, what);
        for (String segment : name.split("\\.", -1)) {
            try {
                requireMethodName(segment);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("not a binary class name: '" + name + "'", e);
            }
        }
    }

    private static void requireTypeName(String name, String what) {
        Objects.requireNonNull(name, what);
        String component = name;
        while (component.endsWith("[]")) {
            component = component.substring(0, component.length() - 2);
        }
        try {
            requireClassName(component, what);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("not a " + what + ": '" + name + "'", e);
        }
    }
}
