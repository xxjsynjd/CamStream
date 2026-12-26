package androidx.annotation;
import java.lang.annotation.*;
@Retention(RetentionPolicy.SOURCE)
public @interface StringDef { String[] value() default {}; }
