package androidx.annotation;
import java.lang.annotation.*;
@Retention(RetentionPolicy.SOURCE)
public @interface IntDef { int[] value() default {}; boolean flag() default false; }
