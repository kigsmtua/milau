package io.github.kigsmtua.milau.core.lambda;

import java.lang.constant.ClassDesc;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Names, loads and converts the JVM types lambda jobs store. */
final class JvmTypes {

    private static final Map<String, Class<?>> PRIMITIVES = Map.of(
            "boolean", boolean.class, "byte", byte.class, "char", char.class, "short", short.class,
            "int", int.class, "long", long.class, "float", float.class, "double", double.class,
            "void", void.class);

    /** The platform classes an argument may be stored as when the parameter type is wider. */
    private static final Set<Class<?>> PLATFORM_ARGUMENT_TYPES = Set.of(
            Boolean.class, Byte.class, Character.class, Short.class, Integer.class, Long.class, Float.class,
            Double.class, String.class, BigDecimal.class, BigInteger.class, UUID.class,
            List.class, Set.class, Map.class, Collection.class);

    private JvmTypes() {
    }

    /** The name a type is stored under: {@link Class#getTypeName()}. */
    static String name(Class<?> type) {
        return type.getTypeName();
    }

    /**
     * Loads a type by the name {@link #name} gives it.
     *
     * @throws ClassNotFoundException if there is no such type
     */
    static Class<?> load(String name, ClassLoader loader) throws ClassNotFoundException {
        int dimensions = 0;
        String component = name;
        while (component.endsWith("[]")) {
            component = component.substring(0, component.length() - 2);
            dimensions++;
        }
        Class<?> type = PRIMITIVES.get(component);
        if (type == null) {
            type = Class.forName(component, false, loader);
        }
        for (int i = 0; i < dimensions; i++) {
            type = type.arrayType();
        }
        return type;
    }

    /**
     * Loads the type a bytecode descriptor names.
     *
     * @throws ClassNotFoundException if there is no such type
     */
    static Class<?> load(ClassDesc desc, ClassLoader loader) throws ClassNotFoundException {
        String descriptor = desc.descriptorString();
        if (desc.isPrimitive()) {
            return switch (descriptor.charAt(0)) {
                case 'Z' -> boolean.class;
                case 'B' -> byte.class;
                case 'C' -> char.class;
                case 'S' -> short.class;
                case 'I' -> int.class;
                case 'J' -> long.class;
                case 'F' -> float.class;
                case 'D' -> double.class;
                default -> void.class;
            };
        }
        if (desc.isArray()) {
            return Class.forName(descriptor.replace('/', '.'), false, loader);
        }
        return Class.forName(descriptor.substring(1, descriptor.length() - 1).replace('/', '.'), false, loader);
    }

    /**
     * Finds a method by name and exact parameter types on {@code owner}, its superclasses or its
     * interfaces: where a call through {@code owner} resolves.
     */
    static Optional<Method> findMethod(Class<?> owner, String name, Class<?>[] parameterTypes) {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            Optional<Method> found = declared(type, name, parameterTypes);
            if (found.isPresent()) {
                return found;
            }
        }
        var queue = new ArrayDeque<Class<?>>();
        Set<Class<?>> seen = new HashSet<>();
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            queue.addAll(List.of(type.getInterfaces()));
        }
        while (!queue.isEmpty()) {
            Class<?> type = queue.poll();
            if (seen.add(type)) {
                Optional<Method> found = declared(type, name, parameterTypes);
                if (found.isPresent()) {
                    return found;
                }
                queue.addAll(List.of(type.getInterfaces()));
            }
        }
        return Optional.empty();
    }

    private static Optional<Method> declared(Class<?> type, String name, Class<?>[] parameterTypes) {
        Method bridge = null;
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) && Arrays.equals(method.getParameterTypes(), parameterTypes)) {
                if (!method.isBridge()) {
                    return Optional.of(method);
                }
                bridge = method;
            }
        }
        return Optional.ofNullable(bridge);
    }

    /**
     * The type an argument is stored as, so it reads back as what it was: the parameter's type, unless
     * the argument's class is more specific and can be named (a record for an {@code Object} or
     * type-variable parameter, a subclass for its superclass). Collection and map parameters keep their
     * declared type, so their element types are kept.
     */
    static String argumentType(Class<?> parameter, Object argument) {
        if (argument == null || parameter.isPrimitive()) {
            return name(parameter);
        }
        Class<?> actual = argument instanceof Enum<?> constant ? constant.getDeclaringClass() : argument.getClass();
        if (actual == parameter || Collection.class.isAssignableFrom(parameter)
                || Map.class.isAssignableFrom(parameter)) {
            return name(parameter);
        }
        if (storable(actual)) {
            return name(actual);
        }
        // An implementation class such as List.of()'s: store it as the interface it implements.
        for (Class<?> type : List.of(List.class, Set.class, Map.class, Collection.class)) {
            if (type.isInstance(argument) && parameter.isAssignableFrom(type)) {
                return name(type);
            }
        }
        return name(parameter);
    }

    /**
     * Whether a class belongs to the Java platform: loaded by the boot or platform class loader. Lambda
     * jobs never call platform methods, and store platform classes as argument types only from a short
     * list, so a job written into storage by hand cannot make a server exit or build arbitrary JDK
     * objects.
     */
    static boolean isPlatform(Class<?> type) {
        Class<?> component = type;
        while (component.isArray()) {
            component = component.getComponentType();
        }
        if (component.isPrimitive()) {
            return false;
        }
        ClassLoader loader = component.getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader();
    }

    /**
     * Whether a class may be stored as an argument type, to read an argument back as: an application
     * class, or a platform class that is plain data. Implementation classes such as
     * {@code List.of()}'s cannot be named.
     */
    static boolean storable(Class<?> type) {
        if (type.isHidden() || type.isAnonymousClass() || type.isLocalClass() || type.isSynthetic()) {
            return false;
        }
        if (type.isArray()) {
            return storable(type.getComponentType());
        }
        if (type.isPrimitive()) {
            return true;
        }
        if (isPlatform(type)) {
            return PLATFORM_ARGUMENT_TYPES.contains(type)
                    || type.getPackageName().equals("java.time") && Modifier.isPublic(type.getModifiers());
        }
        return Modifier.isPublic(type.getModifiers()) || !type.getName().startsWith("kotlin.");
    }

    /**
     * The type to read an argument back as: the parameter's generic type when the argument was stored
     * as the parameter's type, so {@code List<Order>} reads its elements as orders.
     *
     * @throws ClassNotFoundException if the stored argument type does not exist
     * @throws IllegalArgumentException if the stored argument type is not a {@linkplain #storable
     *     storable} subtype of the parameter type
     */
    static Type readType(Method method, int index, String argumentType, ClassLoader loader)
            throws ClassNotFoundException {
        Class<?> parameter = method.getParameterTypes()[index];
        if (argumentType.equals(name(parameter))) {
            return method.getGenericParameterTypes()[index];
        }
        Class<?> type = load(argumentType, loader);
        if (parameter.isPrimitive() || !parameter.isAssignableFrom(type) || !storable(type)) {
            throw new IllegalArgumentException("argument " + (index + 1) + " cannot be read as " + argumentType
                    + ": it is not a storable subtype of the parameter type " + name(parameter));
        }
        return type;
    }

    /**
     * Whether a value read back can stand in for the argument that was written: it has the same
     * {@linkplain #shape shape}, so the method gets the same kinds of values.
     */
    static boolean readsBackAs(Object written, Object read) {
        return written == read || shape(written).equals(shape(read));
    }

    /**
     * Describes the classes a value is made of: its own class, or for a collection, map or array the
     * classes of its elements, keys and values, recursively. Collection and map implementations are
     * left out, since an argument read back as an {@code ArrayList} serves a {@code List} parameter as
     * well as a {@code List.of()} does; an element read back as a map in place of a record does not.
     */
    static String shape(Object value) {
        return switch (value) {
            case null -> "null";
            case Enum<?> constant -> constant.getDeclaringClass().getName();
            case Collection<?> collection -> "Collection" + shapes(collection.stream().map(JvmTypes::shape).toList());
            case Map<?, ?> map -> "Map" + shapes(map.entrySet().stream()
                    .map(entry -> shape(entry.getKey()) + "=" + shape(entry.getValue()))
                    .toList());
            case Object[] array -> array.getClass().getName() + shapes(Arrays.stream(array).map(JvmTypes::shape).toList());
            default -> value.getClass().getName();
        };
    }

    private static String shapes(List<String> elements) {
        return new TreeSet<>(elements).toString();
    }

    /**
     * Converts a value the bytecode computed to a parameter type: the JVM keeps {@code boolean},
     * {@code byte}, {@code char} and {@code short} values as {@code int}s.
     */
    static Object coerce(Object value, Class<?> type) {
        if (!type.isPrimitive() || value == null) {
            return value;
        }
        if (type == boolean.class) {
            return value instanceof Boolean b ? b : asNumber(value).intValue() != 0;
        }
        if (type == char.class) {
            return value instanceof Character c ? c : (char) asNumber(value).intValue();
        }
        Number number = asNumber(value);
        if (type == byte.class) {
            return (byte) number.intValue();
        }
        if (type == short.class) {
            return (short) number.intValue();
        }
        if (type == int.class) {
            return number.intValue();
        }
        if (type == long.class) {
            return number.longValue();
        }
        if (type == float.class) {
            return number.floatValue();
        }
        return number.doubleValue();
    }

    /** A JVM {@code int}-category or wider value as a number. */
    static Number asNumber(Object value) {
        return switch (value) {
            case Number number -> number;
            case Character c -> (int) c;
            case Boolean b -> b ? 1 : 0;
            default -> throw new IllegalArgumentException("not a number: " + value.getClass().getName());
        };
    }
}
