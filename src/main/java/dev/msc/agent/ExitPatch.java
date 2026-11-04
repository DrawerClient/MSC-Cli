package dev.msc.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 让同进程内嵌的服务端停服之后宿主进程还活着。
 *
 * 起因是反汇编看到的事实：DedicatedServer.onServerExit()（停服流程的最后一步）末尾写死了
 * System.exit(abnormalExit ? 70 : 0)。服务端一停就带走宿主 JVM，停服之后的类加载器卸载就永远测不到。
 *
 * 做法是把那一条 invokestatic 换成 pop + 两个 nop —— 指令数不变、栈深只减不增，
 * 前面的 hasFullyShutdown=true 等收尾逻辑照常跑完，只是不再退出进程。
 *
 * 为什么不用 SecurityManager 拦：本机 JDK 21.0.10 上 System.setSecurityManager 已经直接抛
 * UnsupportedOperationException（实测），根本没有检查点可用。
 */
public final class ExitPatch implements ClassFileTransformer {
    private static final String TARGET_CLASS = "net/minecraft/server/dedicated/DedicatedServer";
    private static final AtomicInteger PATCHED = new AtomicInteger();

    public static void premain(String argument, Instrumentation instrumentation) {
        instrumentation.addTransformer(new ExitPatch());
    }

    public static int patchedCount() {
        return PATCHED.get();
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                             ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (!TARGET_CLASS.equals(className)) {
            return null;
        }
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassWriter writer = new ClassWriter(reader, 0);
            reader.accept(new SkipServerExit(writer), 0);
            byte[] patchedBytes = writer.toByteArray();
            System.err.println("[MSC-agent] 已改掉 " + TARGET_CLASS + ".onServerExit 里的 System.exit，"
                    + "累计替换 " + PATCHED.get() + " 处");
            return patchedBytes;
        } catch (RuntimeException failure) {
            System.err.println("[MSC-agent] 补丁未生效，服务器停止时仍会带走本进程: " + failure);
            return null;
        }
    }

    private static final class SkipServerExit extends ClassVisitor {
        SkipServerExit(ClassVisitor downstream) {
            super(Opcodes.ASM9, downstream);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (!"onServerExit".equals(name) || !"()V".equals(descriptor)) {
                return downstream;
            }
            return new MethodVisitor(Opcodes.ASM9, downstream) {
                @Override
                public void visitMethodInsn(int opcode, String owner, String methodName,
                                             String methodDescriptor, boolean isInterface) {
                    boolean isServerExit = opcode == Opcodes.INVOKESTATIC
                            && "java/lang/System".equals(owner)
                            && "exit".equals(methodName)
                            && "(I)V".equals(methodDescriptor);
                    if (isServerExit) {
                        PATCHED.incrementAndGet();
                        super.visitInsn(Opcodes.POP);
                        super.visitInsn(Opcodes.NOP);
                        super.visitInsn(Opcodes.NOP);
                        return;
                    }
                    super.visitMethodInsn(opcode, owner, methodName, methodDescriptor, isInterface);
                }
            };
        }
    }
}
