package demo.mapper;

import demo.dto.RowDto;

@DemoMapper
public interface GrantRepairCandidateMapper {
    RowDto toRow(GrantRepairCandidateProjection projection);

    interface GrantRepairCandidateProjection {
        String getUserLogin();

        String getRealmId();
    }
}
