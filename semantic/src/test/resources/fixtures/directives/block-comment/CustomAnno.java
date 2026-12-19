package demo;
/* jakiri-ignore[unwired-code]: reflective annotation type
 * additional context on second line
 */
@Deprecated
@interface CustomAnno {
    String value() default "";
}
