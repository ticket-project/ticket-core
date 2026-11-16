/**
 * {@code ArchitectureRulesTest}의 "컨트롤러의 AuthenticatedMember에는 @AuthenticationPrincipal" 규칙이 누락을 실제로 잡는지 확인하는 fixture다.
 *
 * <p>규칙이 {@code @RestController}를 보므로 fixture에도 그 어노테이션이 있다. 그래서 {@code com.ticket} 밖에 둔다 — 안에 두면 앱의 component scan이 전체
 * context 테스트마다 이 클래스를 bean으로 올린다. 실행되지 않는 코드다.
 */
package archfixture.principal;
