package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

import java.util.Objects;

/**
 * One COM vtable slot bound to a fixed, reusable native argument container.
 *
 * <p>Binding resolves the vtable function once. Mutating an existing method argument only replaces
 * a reference in the retained array; it does not create a caller varargs array on invocation.
 * JNA's public {@link Function#invokeInt(Object[])} still clones that retained array internally.</p>
 */
final class ComVtableMethod {
    private final Function function;
    private final Object[] nativeArguments;

    private ComVtableMethod(Function function, Object[] nativeArguments) {
        this.function = function;
        this.nativeArguments = nativeArguments;
    }

    static ComVtableMethod bind(Pointer interfacePointer, int slot, Object... methodArguments) {
        Pointer checkedPointer = Objects.requireNonNull(
                interfacePointer,
                "COM interface pointer must not be null"
        );
        if(slot < 0) {
            throw new IllegalArgumentException("COM vtable slot must not be negative: " + slot);
        }
        Object[] checkedArguments = Objects.requireNonNull(
                methodArguments,
                "COM method arguments must not be null"
        );
        Object[] nativeArguments = new Object[checkedArguments.length + 1];
        nativeArguments[0] = checkedPointer;
        System.arraycopy(checkedArguments, 0, nativeArguments, 1, checkedArguments.length);

        Pointer vtable = checkedPointer.getPointer(0);
        Pointer functionPointer = vtable.getPointer((long) slot * Native.POINTER_SIZE);
        return new ComVtableMethod(
                ComObject.vtableFunction(functionPointer),
                nativeArguments
        );
    }

    int invokeHresult() {
        return function.invokeInt(nativeArguments);
    }

    void setMethodArgument(int index, Object value) {
        nativeArguments[Objects.checkIndex(index + 1, nativeArguments.length)] = value;
    }
}
