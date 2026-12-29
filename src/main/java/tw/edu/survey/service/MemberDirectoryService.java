package tw.edu.survey.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.MemberDirectoryDao;
import tw.edu.survey.dao.MemberDirectoryDao.MemberSummary;

@Service
public class MemberDirectoryService {
    private static final int PAGE_SIZE = 10;
    private final MemberDirectoryDao members;

    public MemberDirectoryService(MemberDirectoryDao members) {
        this.members = members;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MemberPage list(Role role, Boolean suspended, int page) {
        String roleName = role == null ? null : role.name();
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = members.count(roleName, suspended);
        List<MemberSummary> items = offset < totalItems
                ? members.findPage(roleName, suspended, PAGE_SIZE, offset) : List.of();
        return new MemberPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    public enum Role {
        MEMBER, ADMIN, SUPER_ADMIN
    }

    public record MemberPage(List<MemberSummary> items, int page, int pageSize, long totalItems, long totalPages) {
    }
}
