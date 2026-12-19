package testap;

import java.io.IOException;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedSourceVersion;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;

@SupportedAnnotationTypes("demo.mapper.Mapper")
@SupportedSourceVersion(SourceVersion.RELEASE_21)
public class MiniMapperAp extends AbstractProcessor {
    private boolean done;

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (done || annotations.isEmpty()) {
            return false;
        }
        done = true;
        try {
            try (var w = processingEnv
                    .getFiler()
                    .createSourceFile("demo.mapper.GrantRepairCandidateMapperImpl")
                    .openWriter()) {
                w.write("""
                        package demo.mapper;

                        public class GrantRepairCandidateMapperImpl implements GrantRepairCandidateMapper {
                            @Override
                            public RowDto toRow(GrantRepairCandidateProjection p) {
                                return new RowDto(p.getUserLogin(), p.getRealmId());
                            }
                        }
                        """);
            }
            try (var w = processingEnv
                    .getFiler()
                    .createSourceFile("demo.mapper.PlainContractImpl")
                    .openWriter()) {
                w.write("""
                        package demo.mapper;

                        public class PlainContractImpl implements PlainContract {
                            @Override
                            public String value() {
                                return "gen";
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
