package io.github.kigsmtua.milau.core.lambda;

import io.github.kigsmtua.milau.core.client.IocJobLambda;
import io.github.kigsmtua.milau.core.client.JobLambda;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.PseudoInstruction;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.NopInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a job lambda calls, read from its bytecode: the one method, and how to compute each argument
 * from the values the lambda captured. Reading bytecode is slow, so a plan is made once per lambda
 * expression in the source and cached; {@link #arguments} then runs per job.
 *
 * <p>A plan is made in one of two ways:
 *
 * <ul>
 *   <li><b>Method reference</b> ({@code mailer::sendDigest}, {@code Mailer::sendDigest}): the lambda's
 *       implementation is the target method itself, and its inputs are the arguments.
 *   <li><b>Lambda body</b> ({@code () -> mailer.sendWelcome(userId, "en")}): the compiler put the body
 *       in a private method of the class that wrote it, taking the captured values and then the
 *       lambda's own parameters. The body is read as straight-line code with a symbolic stack, which
 *       must end up making exactly one call; each argument of that call becomes an {@link Expr} over
 *       the inputs. Anything else is rejected with an {@link UnsupportedJobLambdaException} that names
 *       what was found.
 * </ul>
 *
 * @param owner the class the method is called through, which a {@link JobActivator} resolves
 * @param method the method
 * @param argumentExprs how to compute each argument from the lambda's captured values
 */
record LambdaPlan(Class<?> owner, Method method, List<Expr> argumentExprs) {

    private static final String RULE = "A job lambda must be one method call, such as"
            + " () -> service.method(a, b), whose arguments are captured variables, constants, or fields of"
            + " them; compute anything else into a variable before the lambda.";

    private static final String JOB_LAMBDA = internalName(JobLambda.class);
    private static final String IOC_JOB_LAMBDA = internalName(IocJobLambda.class);
    private static final String KOTLIN_INTRINSICS = "kotlin/jvm/internal/Intrinsics";
    private static final Set<String> WRAPPERS = Set.of(
            "java/lang/Boolean", "java/lang/Byte", "java/lang/Character", "java/lang/Short",
            "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double");
    private static final Set<String> UNBOXING = Set.of(
            "booleanValue", "byteValue", "charValue", "shortValue", "intValue", "longValue", "floatValue",
            "doubleValue");

    /** Plans per capturing class, by lambda implementation; dropped with the class. */
    private static final ClassValue<Map<String, LambdaPlan>> PLANS = new ClassValue<>() {
        @Override
        protected Map<String, LambdaPlan> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    /**
     * Returns the plan for a lambda, from the cache when this lambda expression was planned before.
     *
     * @param lambda the lambda's serialized form
     * @param loader the class loader of the lambda's class
     * @throws UnsupportedJobLambdaException if the lambda is not one Milau can store
     */
    static LambdaPlan of(SerializedLambda lambda, ClassLoader loader) {
        Class<?> capturing = load(lambda.getCapturingClass(), loader, "the class that wrote the lambda");
        String key = lambda.getImplClass() + "." + lambda.getImplMethodName() + lambda.getImplMethodSignature()
                + "/" + lambda.getImplMethodKind() + "/" + lambda.getFunctionalInterfaceClass()
                + lambda.getInstantiatedMethodType();
        Map<String, LambdaPlan> plans = PLANS.get(capturing);
        LambdaPlan plan = plans.get(key);
        if (plan == null) {
            plan = new Planner(lambda, capturing, loader).plan();
            plans.putIfAbsent(key, plan);
        }
        return plan;
    }

    /**
     * Computes the arguments of the call from the values this lambda instance captured, converted to
     * the method's parameter types.
     *
     * @throws UnsupportedJobLambdaException if an argument cannot be computed, such as a field of
     *     {@code null}
     */
    List<Object> arguments(SerializedLambda lambda) {
        Object[] inputs = new Object[lambda.getCapturedArgCount()];
        for (int i = 0; i < inputs.length; i++) {
            inputs[i] = lambda.getCapturedArg(i);
        }
        Class<?>[] parameterTypes = method.getParameterTypes();
        var values = new ArrayList<Object>(parameterTypes.length);
        for (int i = 0; i < parameterTypes.length; i++) {
            try {
                values.add(JvmTypes.coerce(argumentExprs.get(i).evaluate(inputs), parameterTypes[i]));
            } catch (RuntimeException e) {
                throw new UnsupportedJobLambdaException("cannot compute argument " + (i + 1) + " of "
                        + describe(owner, method.getName()) + ": " + e.getMessage(), e);
            }
        }
        return values;
    }

    static String describe(Class<?> type, String method) {
        return type.getName().substring(type.getName().lastIndexOf('.') + 1) + "." + method + "()";
    }

    private static String internalName(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private static Class<?> load(String internalName, ClassLoader loader, String what) {
        try {
            return Class.forName(internalName.replace('/', '.'), false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            throw new UnsupportedJobLambdaException("cannot load " + what + ", " + internalName, e);
        }
    }

    /** One value on the symbolic stack: how it is computed, and its JVM type. */
    private record Value(Expr expr, TypeKind kind) {
    }

    /** The one method call a lambda body makes. */
    private record Call(Class<?> owner, String name, MethodTypeDesc type, boolean isStatic, boolean special,
            Value receiver, List<Value> arguments) {
    }

    /** Makes one plan. Not thread-safe; used once. */
    private static final class Planner {

        private final SerializedLambda lambda;
        private final Class<?> capturing;
        private final ClassLoader loader;
        private final List<Expr> inputs = new ArrayList<>();
        /** The declared type of each input a lambda body reads, by index. */
        private final Map<Integer, Class<?>> inputTypes = new HashMap<>();
        private int line = -1;

        Planner(SerializedLambda lambda, Class<?> capturing, ClassLoader loader) {
            this.lambda = lambda;
            this.capturing = capturing;
            this.loader = loader;
        }

        LambdaPlan plan() {
            String functional = lambda.getFunctionalInterfaceClass();
            boolean ioc = functional.equals(IOC_JOB_LAMBDA);
            if (!ioc && !functional.equals(JOB_LAMBDA)) {
                throw reject("it implements " + functional.replace('/', '.') + ", not "
                        + JobLambda.class.getSimpleName() + " or " + IocJobLambda.class.getSimpleName());
            }
            for (int i = 0; i < lambda.getCapturedArgCount(); i++) {
                inputs.add(new Expr.Input(i));
            }
            if (ioc) {
                inputs.add(new Expr.Service());
            }
            int kind = lambda.getImplMethodKind();
            if (kind == MethodHandleInfo.REF_newInvokeSpecial) {
                throw reject("it is a constructor reference; refer to a method instead");
            }
            Class<?> implClass = LambdaPlan.load(lambda.getImplClass(), loader, "the class of the lambda's method");
            MethodTypeDesc implType = MethodTypeDesc.ofDescriptor(lambda.getImplMethodSignature());
            Class<?>[] implParameters = parameterClasses(implType);
            Method impl = JvmTypes.findMethod(implClass, lambda.getImplMethodName(), implParameters)
                    .orElseThrow(() -> reject("cannot find its method " + lambda.getImplMethodName()));
            if (isLambdaBody(implClass, impl)) {
                return readBody(implClass, impl, implType);
            }
            // A method reference: the implementation is the target, its inputs the receiver and arguments.
            boolean isStatic = kind == MethodHandleInfo.REF_invokeStatic;
            List<Value> values = new ArrayList<>();
            for (Expr input : inputs) {
                values.add(new Value(input, TypeKind.REFERENCE));
            }
            Value receiver = isStatic ? null : values.removeFirst();
            return finish(new Call(implClass, impl.getName(), implType, isStatic,
                    kind == MethodHandleInfo.REF_invokeSpecial, receiver, values));
        }

        /**
         * Whether the lambda's implementation is a compiler-generated body rather than the method a
         * method reference names. javac marks bodies synthetic; Kotlin does not, but names them with a
         * {@code $} and keeps them private to the class that wrote the lambda.
         */
        private boolean isLambdaBody(Class<?> implClass, Method impl) {
            return impl.isSynthetic()
                    || implClass == capturing && Modifier.isPrivate(impl.getModifiers()) && impl.getName().contains("$");
        }

        private LambdaPlan readBody(Class<?> implClass, Method impl, MethodTypeDesc implType) {
            MethodModel model = methodModel(implClass, impl.getName(), implType);
            CodeModel code = model.code().orElseThrow(() -> reject("its method has no code"));
            if (!code.exceptionHandlers().isEmpty()) {
                throw reject("it catches exceptions");
            }
            var locals = new HashMap<Integer, Value>();
            int slot = 0;
            int input = 0;
            if (!model.flags().has(AccessFlag.STATIC)) {
                inputTypes.put(input, implClass);
                locals.put(slot++, new Value(inputs.get(input++), TypeKind.REFERENCE));
            }
            for (ClassDesc parameter : implType.parameterList()) {
                TypeKind kind = TypeKind.from(parameter);
                inputTypes.put(input, load(parameter));
                locals.put(slot, new Value(inputs.get(input++), kind));
                slot += kind.slotSize();
            }
            if (input != inputs.size()) {
                throw reject("its method takes " + input + " values, but " + inputs.size() + " were given");
            }
            var reader = new BodyReader(locals);
            for (CodeElement element : code) {
                if (element instanceof LineNumber number) {
                    line = number.line();
                } else if (element instanceof Instruction instruction && !(element instanceof PseudoInstruction)
                        && reader.step(instruction)) {
                    break;
                }
            }
            Call call = reader.call;
            if (call == null) {
                throw reject("it calls no method");
            }
            return finish(call);
        }

        private MethodModel methodModel(Class<?> implClass, String name, MethodTypeDesc type) {
            ClassModel model = classModel(implClass);
            String descriptor = type.descriptorString();
            return model.methods().stream()
                    .filter(m -> m.methodName().equalsString(name) && m.methodType().equalsString(descriptor))
                    .findFirst()
                    .orElseThrow(() -> reject("cannot find its method " + name + " in the bytecode"));
        }

        private ClassModel classModel(Class<?> type) {
            String resource = "/" + internalName(type) + ".class";
            byte[] bytes;
            try (InputStream in = type.getResourceAsStream(resource)) {
                if (in == null) {
                    throw reject("cannot read the bytecode of " + type.getName());
                }
                bytes = in.readAllBytes();
            } catch (IOException e) {
                throw new UnsupportedJobLambdaException("cannot read the bytecode of " + type.getName(), e);
            }
            return ClassFile.of().parse(bytes);
        }

        /** The declared type of a value, when it is known. */
        private Class<?> staticType(Expr expr) {
            return switch (expr) {
                case Expr.Input input -> inputTypes.get(input.index());
                case Expr.GetField read -> read.field().getType();
                case Expr.GetStatic read -> read.field().getType();
                case Expr.Cast cast -> cast.type();
                default -> null;
            };
        }

        /**
         * Whether {@code type}, or a type it inherits from, declares a final field whose constant is
         * {@code value} and which the lambda's class may read: what javac's read of a constant field
         * qualified by a {@code type} object compiles to.
         */
        private boolean declaresConstant(Class<?> type, ConstantDesc value) {
            if (type == null || type.isPrimitive() || type.isArray()) {
                return false;
            }
            for (FieldModel field : classModel(type).fields()) {
                if (field.flags().has(AccessFlag.FINAL) && accessible(type, field)
                        && field.findAttribute(Attributes.constantValue())
                                .map(ConstantValueAttribute::constant)
                                .map(constant -> constant.constantValue().equals(value))
                                .orElse(false)) {
                    return true;
                }
            }
            if (type.getSuperclass() != null && declaresConstant(type.getSuperclass(), value)) {
                return true;
            }
            for (Class<?> parent : type.getInterfaces()) {
                if (declaresConstant(parent, value)) {
                    return true;
                }
            }
            return false;
        }

        private boolean accessible(Class<?> declaring, FieldModel field) {
            if (field.flags().has(AccessFlag.PUBLIC)) {
                return true;
            }
            if (field.flags().has(AccessFlag.PRIVATE)) {
                return declaring.getNestHost() == capturing.getNestHost();
            }
            return declaring.getPackageName().equals(capturing.getPackageName())
                    || field.flags().has(AccessFlag.PROTECTED) && declaring.isAssignableFrom(capturing);
        }

        private LambdaPlan finish(Call call) {
            if (call.owner().isArray()) {
                throw reject("it calls " + call.name() + "() on an array");
            }
            if (call.owner().isHidden()) {
                throw reject("it calls a method of the hidden class " + call.owner().getName());
            }
            String target = describe(call.owner(), call.name());
            Method method = JvmTypes.findMethod(call.owner(), call.name(), parameterClasses(call.type()))
                    .orElseThrow(() -> reject("cannot find the method " + target));
            if (JvmTypes.isPlatform(call.owner()) || JvmTypes.isPlatform(method.getDeclaringClass())) {
                throw reject("it calls " + method.getDeclaringClass().getName() + "." + call.name()
                        + "(), a method of the Java platform; a job calls a method of your own code");
            }
            if (method.isSynthetic()) {
                throw reject("it calls " + target + ", which the compiler generated, as Kotlin does for"
                        + " default arguments; pass every argument");
            }
            if (call.special() && !Modifier.isPrivate(method.getModifiers())) {
                throw reject("it calls super." + call.name() + "(); call the method on an object instead");
            }
            if (Modifier.isStatic(method.getModifiers()) != call.isStatic()) {
                throw reject("the method " + target + " changed between static and instance");
            }
            if (call.receiver() != null && call.receiver().expr() instanceof Expr.Const) {
                throw reject("it calls " + target + " on a constant");
            }
            var arguments = new ArrayList<Expr>();
            for (int i = 0; i < call.arguments().size(); i++) {
                Expr argument = call.arguments().get(i).expr();
                if (argument.uses(Expr.Service.class)) {
                    throw reject("argument " + (i + 1) + " of " + target + " uses the service the job runs on;"
                            + " the service can only be the object the method is called on");
                }
                arguments.add(argument);
            }
            return new LambdaPlan(call.owner(), method, List.copyOf(arguments));
        }

        private Class<?>[] parameterClasses(MethodTypeDesc type) {
            Class<?>[] classes = new Class<?>[type.parameterCount()];
            for (int i = 0; i < classes.length; i++) {
                classes[i] = load(type.parameterType(i));
            }
            return classes;
        }

        private Class<?> load(ClassDesc desc) {
            try {
                return JvmTypes.load(desc, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                throw new UnsupportedJobLambdaException(where() + ": cannot load " + desc.displayName(), e);
            }
        }

        private String where() {
            String at = line < 0 ? "" : ", line " + line;
            return "Milau cannot make a job of the lambda in " + capturing.getName() + at;
        }

        private UnsupportedJobLambdaException reject(String problem) {
            return new UnsupportedJobLambdaException(where() + ": " + problem + ". " + RULE);
        }

        /** Reads a lambda body's instructions onto a symbolic stack. */
        private final class BodyReader {

            private final Map<Integer, Value> locals;
            private final Deque<Value> stack = new ArrayDeque<>();
            /** What {@code Objects.requireNonNull} returns: only discarding it is understood. */
            private final Value nullChecked = new Value(new Expr.Const(null), TypeKind.REFERENCE);
            /**
             * Instructions read since a {@code requireNonNull}: javac's constant-field read must go on
             * with {@code pop} and then the constant; anything else is the lambda's own call.
             */
            private int afterNullCheck = -1;
            /** The declared type of the object {@code requireNonNull} checked. */
            private Class<?> nullCheckedType;
            private Call call;

            BodyReader(Map<Integer, Value> locals) {
                this.locals = locals;
            }

            /** Reads one instruction; returns {@code true} at the end of the body. */
            boolean step(Instruction instruction) {
                if (afterNullCheck >= 0) {
                    afterNullCheck++;
                    if (afterNullCheck == 1 && instruction.opcode() != Opcode.POP
                            && !(instruction instanceof StoreInstruction)) {
                        afterNullCheck = -1; // its result is used: usable() rejects that
                    } else if (afterNullCheck == 1 ? instruction.opcode() != Opcode.POP
                            : !(instruction instanceof ConstantInstruction constant)
                                    || constant.opcode() == Opcode.ACONST_NULL
                                    || !declaresConstant(nullCheckedType, constant.constantValue())) {
                        throw reject("it calls Objects.requireNonNull() and another method;"
                                + " a job lambda calls exactly one method");
                    } else if (afterNullCheck == 2) {
                        afterNullCheck = -1;
                    }
                }
                switch (instruction) {
                    case LoadInstruction load -> stack.push(Optional.ofNullable(locals.get(load.slot()))
                            .orElseThrow(() -> reject("it reads a variable before setting it")));
                    case StoreInstruction store -> locals.put(store.slot(), pop());
                    case ConstantInstruction constant ->
                            stack.push(new Value(new Expr.Const(constant(constant)), constant.typeKind()));
                    case FieldInstruction field -> field(field);
                    case InvokeInstruction invoke -> invoke(invoke);
                    case InvokeDynamicInstruction dynamic -> throw reject(
                            dynamic.bootstrapMethod().owner().displayName().equals("StringConcatFactory")
                                    ? "it joins strings"
                                    : "it creates another lambda or uses invokedynamic");
                    case TypeCheckInstruction check when check.opcode() == Opcode.CHECKCAST -> {
                        Value value = pop();
                        stack.push(new Value(
                                new Expr.Cast(usable(value).expr(), load(check.type().asSymbol())), TypeKind.REFERENCE));
                    }
                    case ConvertInstruction convert -> stack.push(
                            new Value(new Expr.Convert(usable(pop()).expr(), convert.toType()), convert.toType()));
                    case StackInstruction operation -> stackOperation(operation);
                    case ReturnInstruction ignored -> {
                        return true;
                    }
                    case NopInstruction ignored -> {
                    }
                    case BranchInstruction ignored -> throw reject("it has a condition or a loop");
                    case LookupSwitchInstruction ignored -> throw reject("it has a switch");
                    case TableSwitchInstruction ignored -> throw reject("it has a switch");
                    case OperatorInstruction operator ->
                            throw reject("it computes a value (" + opcode(operator) + ")");
                    case IncrementInstruction ignored -> throw reject("it computes a value (iinc)");
                    case NewObjectInstruction create ->
                            throw reject("it creates a " + create.className().asSymbol().displayName());
                    case NewPrimitiveArrayInstruction ignored -> throw reject(newArray());
                    case NewReferenceArrayInstruction ignored -> throw reject(newArray());
                    case NewMultiArrayInstruction ignored -> throw reject(newArray());
                    case ArrayLoadInstruction ignored -> throw reject("it reads an array element");
                    case ArrayStoreInstruction ignored -> throw reject("it writes an array element");
                    case ThrowInstruction ignored -> throw reject("it throws an exception");
                    case MonitorInstruction ignored -> throw reject("it synchronizes");
                    default -> throw reject("it uses the " + opcode(instruction) + " instruction");
                }
                return false;
            }

            private static String newArray() {
                return "it creates an array, as varargs calls do; build the array or a list into a variable"
                        + " before the lambda";
            }

            private static String opcode(Instruction instruction) {
                return instruction.opcode().name().toLowerCase(java.util.Locale.ROOT);
            }

            private Value pop() {
                Value value = stack.poll();
                if (value == null) {
                    throw reject("its bytecode is not understood (stack underflow)");
                }
                return value;
            }

            /** A value used as input to something else: the call's result cannot be. */
            private Value usable(Value value) {
                if (value == nullChecked) {
                    throw reject("it uses the result of Objects.requireNonNull()");
                }
                if (value.expr() instanceof Expr.Result) {
                    throw reject("it uses the result of " + describe(call.owner(), call.name()));
                }
                return value;
            }

            private Object constant(ConstantInstruction constant) {
                if (constant.opcode() == Opcode.ACONST_NULL) {
                    return null;
                }
                ConstantDesc value = constant.constantValue();
                return switch (value) {
                    case Integer i -> i;
                    case Long l -> l;
                    case Float f -> f;
                    case Double d -> d;
                    case String s -> s;
                    case ClassDesc type -> load(type);
                    default -> throw reject("it loads a constant Milau cannot store: " + value);
                };
            }

            private void field(FieldInstruction instruction) {
                String name = instruction.name().stringValue();
                TypeKind kind = TypeKind.fromDescriptor(instruction.type().stringValue());
                Opcode opcode = instruction.opcode();
                if (opcode != Opcode.GETFIELD && opcode != Opcode.GETSTATIC) {
                    throw reject("it assigns the field " + name);
                }
                Class<?> owner = load(instruction.owner().asSymbol());
                Field field = findField(owner, name);
                try {
                    if (!field.trySetAccessible()) {
                        throw reject("it reads the field " + owner.getName() + "." + name
                                + ", which its module does not open to Milau");
                    }
                } catch (SecurityException | InaccessibleObjectException e) {
                    throw new UnsupportedJobLambdaException(where() + ": cannot read the field " + name, e);
                }
                if (opcode == Opcode.GETSTATIC) {
                    stack.push(new Value(new Expr.GetStatic(field), kind));
                    return;
                }
                Value target = usable(pop());
                if (target.expr().uses(Expr.Service.class)) {
                    throw reject("it reads the field " + name + " of the service the job runs on;"
                            + " only the method call may use the service");
                }
                stack.push(new Value(new Expr.GetField(target.expr(), field), kind));
            }

            private Field findField(Class<?> owner, String name) {
                for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (field.getName().equals(name)) {
                            return field;
                        }
                    }
                }
                for (Class<?> type : owner.getInterfaces()) {
                    try {
                        return type.getField(name);
                    } catch (NoSuchFieldException e) {
                        // try the next interface
                    }
                }
                throw reject("cannot find the field " + owner.getName() + "." + name);
            }

            private void invoke(InvokeInstruction instruction) {
                String owner = instruction.owner().asInternalName();
                String name = instruction.name().stringValue();
                MethodTypeDesc type = instruction.typeSymbol();
                Opcode opcode = instruction.opcode();
                if (opcode == Opcode.INVOKESTATIC && name.equals("valueOf") && WRAPPERS.contains(owner)
                        && type.parameterCount() == 1 && type.parameterType(0).isPrimitive()) {
                    Value value = usable(pop());
                    stack.push(new Value(new Expr.Convert(value.expr(), TypeKind.from(type.parameterType(0)),
                            true), TypeKind.REFERENCE));
                    return;
                }
                if (opcode == Opcode.INVOKEVIRTUAL && UNBOXING.contains(name) && type.parameterCount() == 0
                        && (WRAPPERS.contains(owner) || owner.equals("java/lang/Number"))) {
                    Value value = usable(pop());
                    TypeKind kind = TypeKind.from(type.returnType());
                    stack.push(new Value(new Expr.Convert(value.expr(), kind, false), kind));
                    return;
                }
                if (opcode == Opcode.INVOKESTATIC && owner.equals(KOTLIN_INTRINSICS)
                        && type.returnType().equals(ConstantDescs.CD_void)) {
                    // Kotlin's null checks of parameters; Milau checks arguments itself.
                    for (int i = 0; i < type.parameterCount(); i++) {
                        pop();
                    }
                    return;
                }
                if (opcode == Opcode.INVOKESTATIC && owner.equals("java/util/Objects")
                        && name.equals("requireNonNull") && type.parameterCount() == 1) {
                    // javac's null check of the object in a qualified read of a constant final field
                    // (`this.tenant`, `order.ID`): requireNonNull(object); pop; ldc constant.
                    Value target = usable(pop());
                    if (target.expr().uses(Expr.Service.class)) {
                        throw reject("it reads a field of the service the job runs on;"
                                + " only the method call may use the service");
                    }
                    stack.push(nullChecked);
                    nullCheckedType = staticType(target.expr());
                    afterNullCheck = 0;
                    return;
                }
                if (call != null) {
                    throw reject("it calls " + describe(call.owner(), call.name()) + " and then " + name
                            + "(); a job lambda calls exactly one method");
                }
                var arguments = new ArrayList<Value>();
                for (int i = 0; i < type.parameterCount(); i++) {
                    arguments.addFirst(usable(pop()));
                }
                boolean isStatic = opcode == Opcode.INVOKESTATIC;
                Value receiver = isStatic ? null : usable(pop());
                Class<?> ownerClass = load(instruction.owner().asSymbol());
                call = new Call(ownerClass, name, type, isStatic, opcode == Opcode.INVOKESPECIAL, receiver,
                        List.copyOf(arguments));
                if (!type.returnType().equals(ConstantDescs.CD_void)) {
                    stack.push(new Value(new Expr.Result(), TypeKind.from(type.returnType())));
                }
            }

            private void stackOperation(StackInstruction instruction) {
                switch (instruction.opcode()) {
                    case POP -> pop();
                    case POP2 -> {
                        if (pop().kind().slotSize() == 1) {
                            pop();
                        }
                    }
                    case DUP -> {
                        Value top = pop();
                        if (top.kind().slotSize() != 1) {
                            throw reject("its bytecode is not understood (dup of a long or double)");
                        }
                        stack.push(top);
                        stack.push(top);
                    }
                    default -> throw reject("it uses the " + opcode(instruction) + " instruction");
                }
            }
        }
    }
}
