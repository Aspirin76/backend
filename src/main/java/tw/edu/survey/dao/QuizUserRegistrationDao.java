package tw.edu.survey.dao;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Repository;

import tw.edu.survey.entity.QuizUser;

@Repository
public class QuizUserRegistrationDao {
    private final EntityManager entityManager;

    public QuizUserRegistrationDao(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public void insert(QuizUser member) {
        entityManager.persist(member);
        entityManager.flush();
    }
}
