package com.ticket.seed;

import java.nio.file.Path;

/** 시드 테스트가 보는 저장소 경로다. Gradle과 IDE 모두 저장소 루트를 작업 디렉터리로 쓴다. 파일이 없으면 읽는 쪽이 경로와 함께 실패한다. */
final class SeedTestPaths {
    private SeedTestPaths() {}

    static Path projectDir() {
        return Path.of("").toAbsolutePath().normalize();
    }

    /** 테스트용 최소 시드 SQL이다. 실행 경로·완전성 판정을 빠르게 확인할 때 쓴다. */
    static Path minimalSeedSql() {
        return projectDir().resolve(Path.of("seed", "src", "test", "resources", "sql", "minimal-curated.sql"));
    }

    static Path seedSql() {
        return projectDir().resolve("seed").resolve("sql").resolve("kopis-curated.sql");
    }
}
