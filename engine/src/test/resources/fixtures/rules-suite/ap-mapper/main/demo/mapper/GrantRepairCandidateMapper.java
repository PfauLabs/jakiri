package demo.mapper;

@Mapper
public interface GrantRepairCandidateMapper {
    RowDto toRow(GrantRepairCandidateProjection projection);

    interface GrantRepairCandidateProjection {
        String getUserLogin();

        String getRealmId();
    }
}
