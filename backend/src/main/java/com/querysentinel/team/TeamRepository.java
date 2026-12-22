package com.querysentinel.team;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface TeamRepository extends JpaRepository<Team, Long> {

	List<Team> findAllByOrderById();

	boolean existsByName(String name);

}
