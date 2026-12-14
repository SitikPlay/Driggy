package com.android.tools.smali.dexlib2.dexbacked;

import com.android.tools.smali.dexlib2.iface.MethodImplementation;

public final class FastDexMethodScanner {

    private FastDexMethodScanner() {}

    /**
     * Нулевая аллокация: проверяет сырые 16-битные кодовые единицы code_item напрямую,
     * не создавая миллионы объектов Instruction. Пропускает метод только если в его
     * байткоде физически нет INVOKE_VIRTUAL/SUPER/STATIC/INTERFACE(/range) на нужные method_idx.
     */
    public static boolean mightContainInvokeTarget(
            MethodImplementation impl,
            boolean[] targetMethodIds
    ) {
        if (!(impl instanceof DexBackedMethodImplementation)) {
            return true;
        }
        DexBackedMethodImplementation dbi = (DexBackedMethodImplementation) impl;
        int insnsSize = dbi.getInstructionsSize();
        if (insnsSize < 3) {
            return false;
        }
        int start = dbi.getInstructionsStartOffset();
        DexBuffer dataBuf = dbi.dexFile.getDataBuffer();
        byte[] buf = dataBuf.getBuf();
        int base = dataBuf.getBaseOffset() + start;
        int limit = base + ((insnsSize - 2) << 1);

        for (int pos = base; pos < limit; pos += 2) {
            int op = buf[pos] & 0xFF;
            if (op == 0x6e || op == 0x6f || op == 0x71 || op == 0x72
                    || op == 0x74 || op == 0x75 || op == 0x77 || op == 0x78) {
                int methodIdx = (buf[pos + 2] & 0xFF) | ((buf[pos + 3] & 0xFF) << 8);
                if (methodIdx < targetMethodIds.length && targetMethodIds[methodIdx]) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Нулевая аллокация: быстрый поиск чтения полей ({@code iget}, {@code iget-object}) по field_idx.
     */
    public static boolean mightContainFieldRead(
            MethodImplementation impl,
            boolean[] targetFieldIds
    ) {
        if (!(impl instanceof DexBackedMethodImplementation)) {
            return true;
        }
        DexBackedMethodImplementation dbi = (DexBackedMethodImplementation) impl;
        int insnsSize = dbi.getInstructionsSize();
        if (insnsSize < 2) {
            return false;
        }
        int start = dbi.getInstructionsStartOffset();
        DexBuffer dataBuf = dbi.dexFile.getDataBuffer();
        byte[] buf = dataBuf.getBuf();
        int base = dataBuf.getBaseOffset() + start;
        int limit = base + ((insnsSize - 1) << 1);

        for (int pos = base; pos < limit; pos += 2) {
            int op = buf[pos] & 0xFF;
            if ((op >= 0x52 && op <= 0x58) || (op >= 0x60 && op <= 0x66)) {
                int fieldIdx = (buf[pos + 2] & 0xFF) | ((buf[pos + 3] & 0xFF) << 8);
                if (fieldIdx < targetFieldIds.length && targetFieldIds[fieldIdx]) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Нулевая аллокация: быстрый поиск 32-битной константы {@code const vAA, #+BBBBbbbb}.
     */
    public static boolean mightContainConstInt(
            MethodImplementation impl,
            int targetValue
    ) {
        return mightContainAnyConstInt(impl, new int[]{targetValue});
    }

    /**
     * Нулевая аллокация: проверяет наличие любой из заданных 32-битных констант {@code const vAA, #+BBBBbbbb}.
     */
    public static boolean mightContainAnyConstInt(
            MethodImplementation impl,
            int[] targetValues
    ) {
        if (!(impl instanceof DexBackedMethodImplementation)) {
            return true;
        }
        DexBackedMethodImplementation dbi = (DexBackedMethodImplementation) impl;
        int insnsSize = dbi.getInstructionsSize();
        if (insnsSize < 3 || targetValues == null || targetValues.length == 0) {
            return false;
        }
        int start = dbi.getInstructionsStartOffset();
        DexBuffer dataBuf = dbi.dexFile.getDataBuffer();
        byte[] buf = dataBuf.getBuf();
        int base = dataBuf.getBaseOffset() + start;
        int limit = base + ((insnsSize - 2) << 1);

        for (int pos = base; pos < limit; pos += 2) {
            if ((buf[pos] & 0xFF) == 0x14) {
                int value = (buf[pos + 2] & 0xFF)
                        | ((buf[pos + 3] & 0xFF) << 8)
                        | ((buf[pos + 4] & 0xFF) << 16)
                        | ((buf[pos + 5] & 0xFF) << 24);
                for (int tv : targetValues) {
                    if (value == tv) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
