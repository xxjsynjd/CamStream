package androidx.annotation;
import java.lang.annotation.*;
@Retention(RetentionPolicy.SOURCE)
public @interface CallSuper { int value() default 0; }
