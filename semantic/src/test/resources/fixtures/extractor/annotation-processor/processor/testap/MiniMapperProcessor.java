package testap;

import java.io.IOException;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedSourceVersion;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;

@SupportedAnnotationTypes("demo.mapper.DemoMapper")
@SupportedSourceVersion(SourceVersion.RELEASE_21)
public class MiniMapperProcessor extends AbstractProcessor {
    private boolean generated;

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (generated || annotations.isEmpty()) {
            return false;
        }
        generated = true;
        try {
            var f = processingEnv.getFiler().createSourceFile("demo.mapper.GrantRepairCandidateMapperImpl");
            try (var w = f.openWriter()) {
                w.write("""
                        package demo.mapper;
                        import demo.dto.RowDto;
                        public class GrantRepairCandidateMapperImpl implements GrantRepairCandidateMapper {
                            @Override
                            public RowDto toRow(GrantRepairCandidateProjection p) {
                                return new RowDto(p.getUserLogin(), p.getRealmId());
                            }
                        }
                        """);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return true;
    }
}
