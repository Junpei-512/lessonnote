package com.mujun.lessonnote.portal;

import com.mujun.lessonnote.notification.NotificationCreated;
import com.mujun.lessonnote.config.JapanTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Controller
public class LessonNoteController {
	private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
	private final JdbcTemplate jdbc;
	private final PasswordEncoder passwordEncoder;
	private final org.springframework.context.ApplicationEventPublisher events;

	/** 画面処理に必要なDB、パスワード暗号化、イベント通知の各機能を受け取ります。 */
	public LessonNoteController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder,
			org.springframework.context.ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
		this.events = events;
	}

	/** 各画面で表示するログイン中アカウント名をモデルへ追加します。 */
	@ModelAttribute("userName")
	String currentUser(Authentication auth) {
		return auth == null ? "" : auth.getName();
	}

	/** ナビゲーションの切り替えに使うログイン中アカウントのロールを追加します。 */
	@ModelAttribute("userRole")
	String currentRole(Authentication auth) {
		return auth == null ? "" : auth.getAuthorities().stream()
				.map(granted -> granted.getAuthority().replace("ROLE_", "")).findFirst().orElse("");
	}

	/** 講師・管理者向けホームに予定、未回答申請、未読数を表示します。 */
	@GetMapping("/")
	String home(Authentication auth, Model model) {
		if (hasRole(auth, "STUDENT") || hasRole(auth, "GUARDIAN")) {
			return "redirect:/my";
		}
		model.addAttribute("today", JapanTime.now().format(DATE_TIME));
		model.addAttribute("schedules", staffSchedules(auth));
		model.addAttribute("requests", pendingRequests(auth));
		model.addAttribute("unread", jdbc.queryForObject(
				"SELECT COUNT(*) FROM notification WHERE account_id = ? AND read_at IS NULL",
				Integer.class, accountId(auth)));
		return "home";
	}

	/** 権限に応じた担当範囲で生徒を検索し、一覧画面へ渡します。 */
	@GetMapping("/students")
	String students(Authentication auth, @RequestParam(defaultValue = "") String q, Model model) {
		String pattern = "%" + q.trim() + "%";
		List<Map<String, Object>> rows;
		if (hasRole(auth, "ADMIN")) {
			rows = jdbc.queryForList("""
					SELECT DISTINCT s.id, s.name, s.name_kana, s.active,
					       GROUP_CONCAT(i.name, '・') AS instruments
					FROM student s LEFT JOIN enrollment e ON e.student_id = s.id
					LEFT JOIN instrument i ON i.id = e.instrument_id
					WHERE s.name LIKE ? OR s.name_kana LIKE ?
					GROUP BY s.id ORDER BY s.name
					""", pattern, pattern);
		} else {
			rows = jdbc.queryForList("""
					SELECT DISTINCT s.id, s.name, s.name_kana, s.active,
					       GROUP_CONCAT(i.name, '・') AS instruments
					FROM student s JOIN enrollment e ON e.student_id = s.id
					JOIN teacher t ON t.id = e.teacher_id
					JOIN account a ON a.id = t.account_id
					JOIN instrument i ON i.id = e.instrument_id
					WHERE a.id = ? AND (s.name LIKE ? OR s.name_kana LIKE ?)
					GROUP BY s.id ORDER BY s.name
					""", accountId(auth), pattern, pattern);
		}
		model.addAttribute("students", rows);
		model.addAttribute("q", q);
		return "students";
	}

	/** 生徒の基本情報、受講コース、直近のレッスン履歴を表示します。 */
	@GetMapping("/students/{studentId}")
	String student(@PathVariable long studentId, Authentication auth, Model model) {
		requireStudentAccess(studentId, auth);
		model.addAttribute("student", jdbc.queryForMap(
				"SELECT id, name, name_kana, note, active FROM student WHERE id = ?", studentId));
		model.addAttribute("enrollments", jdbc.queryForList("""
				SELECT e.id, e.level, e.active, i.name AS instrument_name, t.name AS teacher_name
				FROM enrollment e JOIN instrument i ON i.id = e.instrument_id
				JOIN teacher t ON t.id = e.teacher_id WHERE e.student_id = ? ORDER BY i.name
				""", studentId));
		model.addAttribute("lessons", jdbc.queryForList("""
				SELECT l.id, l.lesson_at, l.status, l.overall_rating, l.instruction, i.name AS instrument_name
				FROM lesson l JOIN enrollment e ON e.id = l.enrollment_id
				JOIN instrument i ON i.id = e.instrument_id
				WHERE e.student_id = ? ORDER BY l.lesson_at DESC LIMIT 20
				""", studentId));
		model.addAttribute("instruments", jdbc.queryForList("SELECT id, name FROM instrument WHERE active = 1"));
		model.addAttribute("teachers", jdbc.queryForList("""
				SELECT t.id, t.name FROM teacher t JOIN account a ON a.id = t.account_id
				WHERE a.active = 1 ORDER BY t.name
				"""));
		return "student-detail";
	}

	/** 管理者入力を検証し、生徒と任意のログインアカウントを登録します。 */
	@PostMapping("/admin/students")
	@Transactional
	String createStudent(@RequestParam String name, @RequestParam(defaultValue = "") String nameKana,
			@RequestParam(defaultValue = "") String email, @RequestParam(defaultValue = "") String password,
			@RequestParam(defaultValue = "") String note, RedirectAttributes redirect) {
		if (name.isBlank() || name.length() > 100 || note.length() > 1000) {
			redirect.addFlashAttribute("error", "氏名または備考の入力を確認してください。");
			return "redirect:/admin";
		}
		Long account = null;
		if (!email.isBlank() || !password.isBlank()) {
			if (!email.contains("@") || password.length() < 12) {
				redirect.addFlashAttribute("error", "生徒ログインを作る場合はメールアドレスと12文字以上のパスワードが必要です。");
				return "redirect:/admin";
			}
			jdbc.update("INSERT INTO account(email, password_hash, role) VALUES (?, ?, 'STUDENT')",
					email.trim(), passwordEncoder.encode(password));
			account = jdbc.queryForObject("SELECT id FROM account WHERE email = ? COLLATE NOCASE",
					Long.class, email.trim());
		}
		jdbc.update("INSERT INTO student(account_id, name, name_kana, note) VALUES (?, ?, ?, ?)",
				account, name.trim(), nameKana.trim(), note.trim());
		redirect.addFlashAttribute("message", "生徒を登録しました。");
		return "redirect:/students";
	}

	/** 講師用アカウントと講師プロフィールを登録します。 */
	@PostMapping("/admin/teachers")
	@Transactional
	String createTeacher(@RequestParam String name, @RequestParam String email, @RequestParam String password,
			RedirectAttributes redirect) {
		if (name.isBlank() || !email.contains("@") || password.length() < 12) {
			redirect.addFlashAttribute("error", "氏名、メールアドレス、12文字以上のパスワードを入力してください。");
			return "redirect:/admin";
		}
		jdbc.update("INSERT INTO account(email, password_hash, role) VALUES (?, ?, 'TEACHER')",
				email.trim(), passwordEncoder.encode(password));
		Long account = jdbc.queryForObject("SELECT id FROM account WHERE email = ? COLLATE NOCASE",
				Long.class, email.trim());
		jdbc.update("INSERT INTO teacher(account_id, name) VALUES (?, ?)", account, name.trim());
		redirect.addFlashAttribute("message", "講師を登録しました。");
		return "redirect:/admin";
	}

	/** 生徒、楽器、主担当講師を検証し、受講コースを登録します。 */
	@PostMapping("/admin/enrollments")
	@Transactional
	String createEnrollment(@RequestParam long studentId, @RequestParam long instrumentId,
			@RequestParam long teacherId, @RequestParam int level, RedirectAttributes redirect) {
		if (level < 1 || level > 5) {
			redirect.addFlashAttribute("error", "レベルは1〜5で指定してください。");
			return "redirect:/students/" + studentId;
		}
		if (jdbc.queryForObject("""
				SELECT COUNT(*) FROM student WHERE id = ? AND active = 1
				""", Integer.class, studentId) != 1
				|| jdbc.queryForObject("SELECT COUNT(*) FROM instrument WHERE id = ? AND active = 1",
						Integer.class, instrumentId) != 1
				|| jdbc.queryForObject("SELECT COUNT(*) FROM teacher WHERE id = ?", Integer.class, teacherId) != 1
				|| jdbc.queryForObject("SELECT COUNT(*) FROM enrollment WHERE student_id = ? AND instrument_id = ?",
						Integer.class, studentId, instrumentId) != 0) {
			redirect.addFlashAttribute("error", "生徒・楽器・講師を確認してください。同じ楽器のコースは1件までです。");
			return "redirect:/students/" + studentId;
		}
		jdbc.update("""
				INSERT INTO enrollment(student_id, instrument_id, teacher_id, level)
				VALUES (?, ?, ?, ?)
				""", studentId, instrumentId, teacherId, level);
		redirect.addFlashAttribute("message", "受講コースを登録しました。");
		return "redirect:/students/" + studentId;
	}

	/** 管理画面で使用する生徒、楽器、講師の選択肢を読み込みます。 */
	@GetMapping("/admin")
	String admin(Model model) {
		model.addAttribute("students", jdbc.queryForList("SELECT id, name FROM student WHERE active = 1 ORDER BY name"));
		model.addAttribute("instruments", jdbc.queryForList("SELECT id, name FROM instrument WHERE active = 1 ORDER BY name"));
		model.addAttribute("teachers", jdbc.queryForList("SELECT id, name FROM teacher ORDER BY name"));
		return "admin";
	}

	/** 楽器別の評価項目一覧と楽器選択肢を管理画面に表示します。 */
	@GetMapping("/admin/skills")
	String skills(Model model) {
		model.addAttribute("instruments", jdbc.queryForList("SELECT id, name FROM instrument ORDER BY name"));
		model.addAttribute("skills", jdbc.queryForList("""
				SELECT si.id, si.name, si.description, si.active, i.name AS instrument_name
				FROM skill_item si JOIN instrument i ON i.id = si.instrument_id
				ORDER BY i.name, si.sort_order, si.id
				"""));
		return "skills";
	}

	/** 入力内容と楽器を検証し、新しい評価項目を追加します。 */
	@PostMapping("/admin/skills")
	String addSkill(@RequestParam long instrumentId, @RequestParam String name,
			@RequestParam(defaultValue = "") String description, RedirectAttributes redirect) {
		if (name.isBlank() || name.length() > 100 || description.length() > 300
				|| jdbc.queryForObject("SELECT COUNT(*) FROM instrument WHERE id = ? AND active = 1",
						Integer.class, instrumentId) != 1
				|| jdbc.queryForObject("SELECT COUNT(*) FROM skill_item WHERE instrument_id = ? AND name = ?",
						Integer.class, instrumentId, name.trim()) != 0) {
			redirect.addFlashAttribute("error", "項目名（100文字以内）と説明（300文字以内）を確認してください。");
			return "redirect:/admin/skills";
		}
		jdbc.update("""
				INSERT INTO skill_item(instrument_id, name, description, sort_order)
				VALUES (?, ?, ?, (SELECT COALESCE(MAX(sort_order), 0) + 1 FROM skill_item WHERE instrument_id = ?))
				""", instrumentId, name.trim(), description.trim(), instrumentId);
		redirect.addFlashAttribute("message", "評価項目を追加しました。");
		return "redirect:/admin/skills";
	}

	/** 評価項目を物理削除せず停止し、過去の記録から参照できる状態を保ちます。 */
	@PostMapping("/admin/skills/{skillId}/deactivate")
	String deactivateSkill(@PathVariable long skillId, RedirectAttributes redirect) {
		jdbc.update("UPDATE skill_item SET active = 0 WHERE id = ?", skillId);
		redirect.addFlashAttribute("message", "評価項目を停止しました。過去の記録は保持されています。");
		return "redirect:/admin/skills";
	}

	/** 保護者アカウントを作成し、指定された複数の生徒へ紐づけます。 */
	@PostMapping("/admin/guardians")
	@Transactional
	String createGuardian(@RequestParam String name, @RequestParam String email, @RequestParam String password,
			@RequestParam List<Long> studentIds, RedirectAttributes redirect) {
		if (name.isBlank() || name.length() > 100 || !email.contains("@") || password.length() < 12
				|| studentIds.isEmpty()) {
			redirect.addFlashAttribute("error", "保護者情報、12文字以上のパスワード、生徒を1人以上指定してください。");
			return "redirect:/admin";
		}
		for (long studentId : studentIds) {
			if (jdbc.queryForObject("SELECT COUNT(*) FROM student WHERE id = ? AND active = 1",
					Integer.class, studentId) != 1) {
				redirect.addFlashAttribute("error", "選択した生徒を確認してください。");
				return "redirect:/admin";
			}
		}
		jdbc.update("INSERT INTO account(email, password_hash, role) VALUES (?, ?, 'GUARDIAN')",
				email.trim(), passwordEncoder.encode(password));
		Long account = jdbc.queryForObject("SELECT id FROM account WHERE email = ? COLLATE NOCASE",
				Long.class, email.trim());
		jdbc.update("INSERT INTO guardian(account_id, name) VALUES (?, ?)", account, name.trim());
		Long guardian = jdbc.queryForObject("SELECT id FROM guardian WHERE account_id = ?", Long.class, account);
		studentIds.stream().distinct().forEach(studentId ->
				jdbc.update("INSERT INTO guardian_student(guardian_id, student_id) VALUES (?, ?)", guardian, studentId));
		redirect.addFlashAttribute("message", "保護者アカウントを登録しました。");
		return "redirect:/admin";
	}

	/** 曲名または作曲者で曲候補を検索し、JSON形式で返します。 */
	@GetMapping("/api/pieces")
	@ResponseBody
	List<Map<String, Object>> searchPieces(@RequestParam(defaultValue = "") String q) {
		return jdbc.queryForList("""
				SELECT id, title, composer FROM piece
				WHERE title LIKE ? OR composer LIKE ? ORDER BY title LIMIT 20
				""", "%" + q.trim() + "%", "%" + q.trim() + "%");
	}

	/** 受講コースの権限、前回の課題、楽器別評価項目を読み込み記録入力画面を表示します。 */
	@GetMapping("/enrollments/{enrollmentId}/lessons/new")
	String newLesson(@PathVariable long enrollmentId, Authentication auth, Model model) {
		Map<String, Object> enrollment = enrollment(enrollmentId);
		requireEnrollmentAccess(enrollment, auth);
		var previous = jdbc.queryForList("""
				SELECT id, lesson_at, homework, overall_rating FROM lesson
				WHERE enrollment_id = ? AND status = 'PUBLISHED' ORDER BY lesson_at DESC LIMIT 1
				""", enrollmentId);
		model.addAttribute("enrollment", enrollment);
		model.addAttribute("previous", previous.isEmpty() ? null : previous.getFirst());
		model.addAttribute("skills", jdbc.queryForList("""
				SELECT id, name, description FROM skill_item
				WHERE instrument_id = ? AND active = 1 ORDER BY sort_order, id
				""", enrollment.get("instrument_id")));
		model.addAttribute("lessonAt", JapanTime.now().withSecond(0).withNano(0).format(
				DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")));
		return "lesson-form";
	}

	/** レッスン入力を検証し、記録・曲・項目別評価を保存して公開通知を送ります。 */
	@PostMapping("/enrollments/{enrollmentId}/lessons")
	@Transactional
	String saveLesson(@PathVariable long enrollmentId, Authentication auth,
			@RequestParam MultiValueMap<String, String> form, RedirectAttributes redirect) {
		Map<String, Object> enrollment = enrollment(enrollmentId);
		requireEnrollmentAccess(enrollment, auth);
		String lessonAt = value(form, "lessonAt").replace('T', ' ').trim();
		String instruction = value(form, "instruction").trim();
		String homework = value(form, "homework").trim();
		List<String> titles = form.getOrDefault("pieceTitle", List.of());
		List<String> composers = form.getOrDefault("composer", List.of());
		List<String> pieceRatings = form.getOrDefault("pieceRating", List.of());
		List<String> progressValues = form.getOrDefault("progress", List.of());
		List<String> pieceComments = form.getOrDefault("pieceComment", List.of());
		int level = integer(form, "level", -1);
		int overall = integer(form, "overallRating", -1);
		boolean validDate;
		try {
			LocalDateTime.parse(lessonAt, DATE_TIME);
			validDate = true;
		} catch (DateTimeParseException exception) {
			validDate = false;
		}
		if (!validDate || instruction.isBlank() || homework.isBlank()
				|| instruction.length() > 2000 || homework.length() > 2000
				|| level < 1 || level > 5 || overall < 1 || overall > 5
				|| value(form, "overallComment").length() > 1000
				|| value(form, "changeNote").length() > 1000
				|| value(form, "privateNote").length() > 1000
				|| titles.isEmpty() || composers.size() != titles.size()
				|| pieceRatings.size() != titles.size() || progressValues.size() != titles.size()
				|| pieceComments.size() != titles.size()) {
			redirect.addFlashAttribute("error", "必須項目、文字数、評価、レベルを確認してください。");
			return "redirect:/enrollments/" + enrollmentId + "/lessons/new";
		}
		if (jdbc.queryForObject("""
				SELECT COUNT(*) FROM lesson WHERE enrollment_id = ? AND lesson_at = ?
				""", Integer.class, enrollmentId, lessonAt) > 0) {
			redirect.addFlashAttribute("error", "同じ受講コース・日時の記録がすでにあります。");
			return "redirect:/enrollments/" + enrollmentId + "/lessons/new";
		}
		Set<String> uniquePieces = new HashSet<>();
		for (int index = 0; index < titles.size(); index++) {
			String title = titles.get(index).trim();
			String composer = composers.get(index).trim();
			int rating = parseInt(pieceRatings.get(index), -1);
			int progress = parseInt(progressValues.get(index), -1);
			if (title.isBlank() || title.length() > 200 || composer.length() > 200
					|| pieceComments.get(index).length() > 500 || rating < 1 || rating > 5
					|| progress < 0 || progress > 100 || !uniquePieces.add(title + "\u0000" + composer)) {
				redirect.addFlashAttribute("error", "曲名・評価・仕上がり度を確認してください。曲の重複は登録できません。");
				return "redirect:/enrollments/" + enrollmentId + "/lessons/new";
			}
		}
		String status = "PUBLISHED".equals(value(form, "status")) ? "PUBLISHED" : "DRAFT";
		int homeworkResult = integer(form, "homeworkResult", 0);
		if (homeworkResult < 0 || homeworkResult > 3
				|| (!value(form, "lessonType").isBlank()
						&& !Set.of("REGULAR", "TRIAL").contains(value(form, "lessonType")))) {
			redirect.addFlashAttribute("error", "レッスン種別または課題達成度が正しくありません。");
			return "redirect:/enrollments/" + enrollmentId + "/lessons/new";
		}
		List<Map.Entry<Long, Integer>> skillScores = new ArrayList<>();
		for (var entry : form.entrySet()) {
			if (entry.getKey().startsWith("skill_") && !entry.getValue().isEmpty()
					&& !entry.getValue().getFirst().isBlank()) {
				try {
					long skillId = Long.parseLong(entry.getKey().substring(6));
					int score = Integer.parseInt(entry.getValue().getFirst());
					int valid = jdbc.queryForObject("""
							SELECT COUNT(*) FROM skill_item WHERE id = ? AND instrument_id = ? AND active = 1
							""", Integer.class, skillId, enrollment.get("instrument_id"));
					if (valid != 1 || score < 1 || score > 5) {
						throw new NumberFormatException();
					}
					skillScores.add(Map.entry(skillId, score));
				} catch (NumberFormatException exception) {
					redirect.addFlashAttribute("error", "項目別評価を確認してください。");
					return "redirect:/enrollments/" + enrollmentId + "/lessons/new";
				}
			}
		}
		String teacherAccount = auth.getName();
		Long teacherId = jdbc.queryForObject("""
				SELECT t.id FROM teacher t JOIN account a ON a.id = t.account_id WHERE a.email = ? COLLATE NOCASE
				""", Long.class, teacherAccount);
		if (!hasRole(auth, "ADMIN") && teacherId.longValue()
				!= ((Number) enrollment.get("teacher_id")).longValue()) {
			throw new AccessDeniedException("This lesson is assigned to another teacher.");
		}
		jdbc.update("""
				INSERT INTO lesson(enrollment_id, teacher_id, lesson_at, lesson_type, level, instruction,
					homework, homework_result, overall_rating, overall_comment, change_note, private_note, status)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", enrollmentId, teacherId, lessonAt,
				value(form, "lessonType").isBlank() ? "REGULAR" : value(form, "lessonType"), level, instruction,
				homework, homeworkResult == 0 ? null : homeworkResult, overall,
				value(form, "overallComment").trim(), value(form, "changeNote").trim(),
				value(form, "privateNote").trim(), status);
		Long lessonId = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
		for (int index = 0; index < titles.size(); index++) {
			String title = titles.get(index).trim();
			String composer = composers.get(index).trim();
			jdbc.update("INSERT INTO piece(title, composer) VALUES (?, ?) ON CONFLICT(title, composer) DO NOTHING",
					title, composer);
			Long pieceId = jdbc.queryForObject("SELECT id FROM piece WHERE title = ? AND composer = ?",
					Long.class, title, composer);
			jdbc.update("""
					INSERT INTO lesson_piece(lesson_id, piece_id, rating, progress, comment)
					VALUES (?, ?, ?, ?, ?)
					""", lessonId, pieceId, parseInt(pieceRatings.get(index), -1),
					parseInt(progressValues.get(index), -1), pieceComments.get(index).trim());
		}
		for (var score : skillScores) {
			jdbc.update("INSERT INTO lesson_skill(lesson_id, skill_item_id, score) VALUES (?, ?, ?)",
					lessonId, score.getKey(), score.getValue());
		}
		if ("PUBLISHED".equals(status)) {
			notifyStudentAndGuardians(enrollment, "レッスン記録が公開されました。", "/my/lessons/" + lessonId);
		}
		redirect.addFlashAttribute("message", status.equals("PUBLISHED") ? "記録を公開しました。" : "下書きを保存しました。");
		return "redirect:/lessons/" + lessonId;
	}

	/** 権限に応じてレッスン詳細、前回比較、公開履歴を画面へ渡します。 */
	@GetMapping({"/lessons/{lessonId}", "/my/lessons/{lessonId}"})
	String lesson(@PathVariable long lessonId, Authentication auth, Model model) {
		Map<String, Object> lesson = jdbc.queryForMap("""
				SELECT l.*, s.id AS student_id, s.name AS student_name, e.id AS enrollment_id,
				       i.name AS instrument_name, t.name AS teacher_name, i.id AS instrument_id
				FROM lesson l JOIN enrollment e ON e.id = l.enrollment_id
				JOIN student s ON s.id = e.student_id JOIN instrument i ON i.id = e.instrument_id
				JOIN teacher t ON t.id = l.teacher_id WHERE l.id = ?
				""", lessonId);
		requireLessonAccess(lesson, auth);
		model.addAttribute("lesson", lesson);
		model.addAttribute("pieces", jdbc.queryForList("""
				SELECT p.title, p.composer, lp.rating, lp.progress, lp.comment
				FROM lesson_piece lp JOIN piece p ON p.id = lp.piece_id WHERE lp.lesson_id = ?
				""", lessonId));
		model.addAttribute("skills", jdbc.queryForList("""
				SELECT si.name, ls.score FROM lesson_skill ls
				JOIN skill_item si ON si.id = ls.skill_item_id WHERE ls.lesson_id = ? ORDER BY si.sort_order
				""", lessonId));
		model.addAttribute("previous", jdbc.queryForList("""
				SELECT id, lesson_at, overall_rating, homework, instruction
				FROM lesson WHERE enrollment_id = ? AND status = 'PUBLISHED' AND lesson_at < ?
				ORDER BY lesson_at DESC LIMIT 1
				""", lesson.get("enrollment_id"), lesson.get("lesson_at")));
		model.addAttribute("history", jdbc.queryForList("""
				SELECT lesson_at, overall_rating FROM lesson
				WHERE enrollment_id = ? AND status = 'PUBLISHED' AND lesson_at <= ?
				ORDER BY lesson_at DESC LIMIT 10
				""", lesson.get("enrollment_id"), lesson.get("lesson_at")));
		return "lesson-detail";
	}

	/** ログイン中の生徒または保護者に、許可された予定と公開記録だけを表示します。 */
	@GetMapping("/my")
	String portal(Authentication auth, Model model) {
		List<Long> studentIds = visibleStudentIds(auth);
		if (studentIds.isEmpty()) {
			model.addAttribute("schedules", List.of());
			model.addAttribute("lessons", List.of());
		} else {
			String placeholders = String.join(",", java.util.Collections.nCopies(studentIds.size(), "?"));
			model.addAttribute("schedules", jdbc.queryForList("""
					SELECT ls.id, ls.start_at, ls.duration_min, ls.status, s.id AS student_id, s.name AS student_name,
					       i.name AS instrument_name, t.name AS teacher_name, ls.confirmed_at
					FROM lesson_schedule ls JOIN enrollment e ON e.id = ls.enrollment_id
					JOIN student s ON s.id = e.student_id JOIN instrument i ON i.id = e.instrument_id
					JOIN teacher t ON t.id = ls.teacher_id
					WHERE s.id IN (""" + placeholders + ") AND ls.status = 'SCHEDULED' AND ls.start_at >= ? ORDER BY ls.start_at LIMIT 20",
					append(studentIds, JapanTime.now().format(DATE_TIME)).toArray()));
			model.addAttribute("lessons", jdbc.queryForList("""
					SELECT l.id, l.lesson_at, l.overall_rating, l.instruction, l.homework, s.name AS student_name,
					       s.id AS student_id, e.id AS enrollment_id, i.name AS instrument_name
					FROM lesson l JOIN enrollment e ON e.id = l.enrollment_id
					JOIN student s ON s.id = e.student_id JOIN instrument i ON i.id = e.instrument_id
					WHERE s.id IN (""" + placeholders + ") AND l.status = 'PUBLISHED' ORDER BY l.lesson_at DESC LIMIT 10",
					studentIds.toArray()));
		}
		model.addAttribute("unread", jdbc.queryForObject(
				"SELECT COUNT(*) FROM notification WHERE account_id = ? AND read_at IS NULL",
				Integer.class, accountId(auth)));
		return "my";
	}

	/** ログイン中アカウントに届いた直近の通知を一覧表示します。 */
	@GetMapping("/notifications")
	String notifications(Authentication auth, Model model) {
		model.addAttribute("notifications", jdbc.queryForList("""
				SELECT id, type, message, link, read_at, created_at
				FROM notification WHERE account_id = ? ORDER BY created_at DESC LIMIT 50
				""", accountId(auth)));
		return "notifications";
	}

	/** 自分宛ての通知だけを既読に更新します。 */
	@PostMapping("/notifications/{notificationId}/read")
	String markNotificationRead(@PathVariable long notificationId, Authentication auth) {
		jdbc.update("""
				UPDATE notification SET read_at = ?
				WHERE id = ? AND account_id = ? AND read_at IS NULL
				""", JapanTime.now().format(DATE_TIME), notificationId, accountId(auth));
		return "redirect:/notifications";
	}

	/** 権限のある次回予定を確認済みにします。 */
	@PostMapping("/my/schedules/{scheduleId}/confirm")
	@Transactional
	String confirm(@PathVariable long scheduleId, Authentication auth, RedirectAttributes redirect) {
		Map<String, Object> schedule = schedule(scheduleId);
		requireScheduleAccess(schedule, auth);
		jdbc.update("UPDATE lesson_schedule SET confirmed_at = ?, version = version + 1 WHERE id = ?",
				JapanTime.now().format(DATE_TIME), scheduleId);
		redirect.addFlashAttribute("message", "次回予定を確認しました。");
		return "redirect:/my";
	}

	/** 対象予定へのアクセスを確認して日程変更申請フォームを表示します。 */
	@GetMapping("/my/schedules/{scheduleId}/change")
	String changeForm(@PathVariable long scheduleId, Authentication auth, Model model) {
		Map<String, Object> schedule = schedule(scheduleId);
		requireScheduleAccess(schedule, auth);
		model.addAttribute("schedule", schedule);
		return "change-form";
	}

	/** 期限と入力値を検証し、予定を維持したまま変更申請を登録します。 */
	@PostMapping("/my/schedules/{scheduleId}/change")
	@Transactional
	String requestChange(@PathVariable long scheduleId, Authentication auth, @RequestParam String reason,
			@RequestParam String newStartAt, RedirectAttributes redirect) {
		Map<String, Object> schedule = schedule(scheduleId);
		requireScheduleAccess(schedule, auth);
		String requestedAt = newStartAt.replace('T', ' ').trim();
		if (reason.isBlank() || reason.length() > 500 || !isDateTime(requestedAt)
				|| !LocalDateTime.parse(requestedAt, DATE_TIME).isAfter(JapanTime.now())) {
			redirect.addFlashAttribute("error", "変更理由（500文字以内）と未来の希望日時を入力してください。");
			return "redirect:/my/schedules/" + scheduleId + "/change";
		}
		LocalDateTime start = LocalDateTime.parse((String) schedule.get("start_at"), DATE_TIME);
		if (JapanTime.now().isAfter(start.minusDays(1).withHour(23).withMinute(59))) {
			redirect.addFlashAttribute("error", "変更申請の期限を過ぎています。");
			return "redirect:/my";
		}
		if (jdbc.queryForObject("""
				SELECT COUNT(*) FROM change_request WHERE schedule_id = ? AND status = 'PENDING'
				""", Integer.class, scheduleId) > 0) {
			redirect.addFlashAttribute("error", "この予定には回答待ちの変更申請があります。");
			return "redirect:/my";
		}
		Long requesterId = accountId(auth);
		jdbc.update("""
				INSERT INTO change_request(schedule_id, requested_by, reason, old_start_at, new_start_at)
				VALUES (?, ?, ?, ?, ?)
				""", scheduleId, requesterId, reason.trim(), schedule.get("start_at"), requestedAt);
		notifyStaff("レッスン日程の変更申請があります。", "/change-requests");
		redirect.addFlashAttribute("message", "変更申請を送信しました。承認までは元の予定のままです。");
		return "redirect:/my";
	}

	/** 開始前の連絡を欠席またはキャンセルとして反映し、保留中の変更申請を取り下げます。 */
	@PostMapping("/my/schedules/{scheduleId}/absence")
	@Transactional
	String reportAbsence(@PathVariable long scheduleId, Authentication auth,
			@RequestParam(defaultValue = "") String reason, RedirectAttributes redirect) {
		Map<String, Object> schedule = schedule(scheduleId);
		requireScheduleAccess(schedule, auth);
		LocalDateTime start = LocalDateTime.parse((String) schedule.get("start_at"), DATE_TIME);
		LocalDateTime now = JapanTime.now();
		if (reason.length() > 500 || !now.isBefore(start)) {
			redirect.addFlashAttribute("error", "欠席連絡の受付時間を過ぎたか、理由が長すぎます。");
			return "redirect:/my";
		}
		String status = now.toLocalDate().isBefore(start.toLocalDate()) ? "CANCELLED" : "ABSENT";
		jdbc.update("""
				UPDATE lesson_schedule SET status = ?, cancel_reason = ?, reported_by = ?, reported_at = ?,
					version = version + 1 WHERE id = ?
				""", status, reason.trim(), accountId(auth), now.format(DATE_TIME), scheduleId);
		jdbc.update("""
				UPDATE change_request SET status = 'WITHDRAWN', decided_at = ?
				WHERE schedule_id = ? AND status = 'PENDING'
				""", now.format(DATE_TIME), scheduleId);
		notifyStaff(status.equals("ABSENT") ? "当日の欠席連絡があります。" : "レッスンのキャンセル連絡があります。",
				"/schedules");
		redirect.addFlashAttribute("message", status.equals("ABSENT") ? "欠席を連絡しました。" : "キャンセルを連絡しました。");
		return "redirect:/my";
	}

	/** 管理者または担当講師が処理できる未回答の変更申請を一覧表示します。 */
	@GetMapping("/change-requests")
	String changeRequests(Authentication auth, Model model) {
		model.addAttribute("requests", pendingRequests(auth));
		return "change-requests";
	}

	/** 権限と講師の予定重複を確認し、申請と新しい予定日時を確定します。 */
	@PostMapping("/change-requests/{requestId}/approve")
	@Transactional
	String approve(@PathVariable long requestId, Authentication auth, RedirectAttributes redirect) {
		Map<String, Object> request = pendingRequest(requestId);
		Map<String, Object> schedule = schedule(((Number) request.get("schedule_id")).longValue());
		requireEnrollmentAccess(enrollment(((Number) schedule.get("enrollment_id")).longValue()), auth);
		String requestedAt = (String) request.get("new_start_at");
		if (hasTeacherConflict(((Number) schedule.get("teacher_id")).longValue(), requestedAt,
				((Number) schedule.get("duration_min")).intValue(), ((Number) schedule.get("id")).longValue())) {
			redirect.addFlashAttribute("error", "希望日時に講師の別の予定が重なっています。申請は未処理のままです。");
			return "redirect:/change-requests";
		}
		LocalDateTime now = JapanTime.now();
		jdbc.update("UPDATE lesson_schedule SET start_at = ?, confirmed_at = NULL, version = version + 1 WHERE id = ?",
				requestedAt, schedule.get("id"));
		jdbc.update("""
				UPDATE change_request SET status = 'APPROVED', reply_comment = ?, decided_by = ?, decided_at = ?
				WHERE id = ? AND status = 'PENDING'
				""", "日程変更を承認しました。", accountId(auth), now.format(DATE_TIME), requestId);
		notifyAccount(((Number) request.get("requested_by")).longValue(), "日程変更が承認されました。",
				"/my");
		redirect.addFlashAttribute("message", "日程変更を承認しました。");
		return "redirect:/change-requests";
	}

	/** 却下コメントを検証して申請へ記録し、申請者に結果を通知します。 */
	@PostMapping("/change-requests/{requestId}/reject")
	@Transactional
	String reject(@PathVariable long requestId, Authentication auth, @RequestParam String comment,
			RedirectAttributes redirect) {
		Map<String, Object> request = pendingRequest(requestId);
		Map<String, Object> schedule = schedule(((Number) request.get("schedule_id")).longValue());
		requireEnrollmentAccess(enrollment(((Number) schedule.get("enrollment_id")).longValue()), auth);
		if (comment.isBlank() || comment.length() > 500) {
			redirect.addFlashAttribute("error", "却下理由は1〜500文字で入力してください。");
			return "redirect:/change-requests";
		}
		jdbc.update("""
				UPDATE change_request SET status = 'REJECTED', reply_comment = ?, decided_by = ?, decided_at = ?
				WHERE id = ? AND status = 'PENDING'
				""", comment.trim(), accountId(auth), JapanTime.now().format(DATE_TIME), requestId);
		notifyAccount(((Number) request.get("requested_by")).longValue(), "日程変更が却下されました。", "/my");
		redirect.addFlashAttribute("message", "申請に回答しました。");
		return "redirect:/change-requests";
	}

	/** 担当範囲の予定と、新規予定登録に必要なコース候補を表示します。 */
	@GetMapping("/schedules")
	String schedules(Authentication auth, Model model) {
		model.addAttribute("schedules", staffSchedules(auth));
		model.addAttribute("enrollments", hasRole(auth, "ADMIN")
				? jdbc.queryForList("""
						SELECT e.id, s.name AS student_name, i.name AS instrument_name
						FROM enrollment e JOIN student s ON s.id = e.student_id
						JOIN instrument i ON i.id = e.instrument_id WHERE e.active = 1 ORDER BY s.name
						""")
				: jdbc.queryForList("""
						SELECT e.id, s.name AS student_name, i.name AS instrument_name
						FROM enrollment e JOIN student s ON s.id = e.student_id
						JOIN instrument i ON i.id = e.instrument_id
						JOIN teacher t ON t.id = e.teacher_id JOIN account a ON a.id = t.account_id
						WHERE e.active = 1 AND a.id = ? ORDER BY s.name
						""", accountId(auth)));
		model.addAttribute("students", jdbc.queryForList("SELECT id, name FROM student WHERE active = 1 ORDER BY name"));
		return "schedules";
	}

	/** コースの権限、日時、所要時間、講師の重複を確認して予定を登録します。 */
	@PostMapping("/schedules")
	String createSchedule(Authentication auth, @RequestParam long enrollmentId, @RequestParam String startAt,
			@RequestParam(defaultValue = "45") int duration, RedirectAttributes redirect) {
		Map<String, Object> enrollment = enrollment(enrollmentId);
		requireEnrollmentAccess(enrollment, auth);
		String normalized = startAt.replace('T', ' ').trim();
		if (!isDateTime(normalized) || duration < 15 || duration > 240) {
			redirect.addFlashAttribute("error", "日時とレッスン時間（15〜240分）を確認してください。");
			return "redirect:/schedules";
		}
		long teacherId = ((Number) enrollment.get("teacher_id")).longValue();
		if (hasTeacherConflict(teacherId, normalized, duration, -1)) {
			redirect.addFlashAttribute("error", "講師の予定が重複しています。");
			return "redirect:/schedules";
		}
		jdbc.update("""
				INSERT INTO lesson_schedule(enrollment_id, teacher_id, start_at, duration_min)
				VALUES (?, ?, ?, ?)
				""", enrollmentId, teacherId, normalized, duration);
		redirect.addFlashAttribute("message", "レッスン予定を登録しました。");
		return "redirect:/schedules";
	}

	/** 管理者には全講師分、講師には自身の今後の予定だけを返します。 */
	private List<Map<String, Object>> staffSchedules(Authentication auth) {
		if (hasRole(auth, "ADMIN")) {
			return jdbc.queryForList("""
					SELECT ls.id, ls.start_at, ls.duration_min, ls.status, s.name AS student_name,
					       i.name AS instrument_name, t.name AS teacher_name, ls.confirmed_at
					FROM lesson_schedule ls JOIN enrollment e ON e.id = ls.enrollment_id
					JOIN student s ON s.id = e.student_id JOIN instrument i ON i.id = e.instrument_id
					JOIN teacher t ON t.id = ls.teacher_id
					WHERE ls.status = 'SCHEDULED' ORDER BY ls.start_at LIMIT 30
					""");
		}
		return jdbc.queryForList("""
				SELECT ls.id, ls.start_at, ls.duration_min, ls.status, s.name AS student_name,
				       i.name AS instrument_name, t.name AS teacher_name, ls.confirmed_at
				FROM lesson_schedule ls JOIN enrollment e ON e.id = ls.enrollment_id
				JOIN student s ON s.id = e.student_id JOIN instrument i ON i.id = e.instrument_id
				JOIN teacher t ON t.id = ls.teacher_id JOIN account a ON a.id = t.account_id
				WHERE a.id = ? AND ls.status = 'SCHEDULED' ORDER BY ls.start_at LIMIT 30
				""", accountId(auth));
	}

	/** 管理者には全件、講師には担当コースの未回答申請だけを返します。 */
	private List<Map<String, Object>> pendingRequests(Authentication auth) {
		if (hasRole(auth, "ADMIN")) {
			return jdbc.queryForList("""
				SELECT cr.id, cr.schedule_id, cr.requested_by, cr.reason, cr.old_start_at, cr.new_start_at,
				       ls.enrollment_id, ls.teacher_id, ls.duration_min, s.name AS student_name,
				       i.name AS instrument_name, t.name AS teacher_name
				FROM change_request cr JOIN lesson_schedule ls ON ls.id = cr.schedule_id
				JOIN enrollment e ON e.id = ls.enrollment_id JOIN student s ON s.id = e.student_id
				JOIN instrument i ON i.id = e.instrument_id JOIN teacher t ON t.id = ls.teacher_id
				WHERE cr.status = 'PENDING' ORDER BY cr.old_start_at
				""");
		}
		return jdbc.queryForList("""
				SELECT cr.id, cr.schedule_id, cr.requested_by, cr.reason, cr.old_start_at, cr.new_start_at,
				       ls.enrollment_id, ls.teacher_id, ls.duration_min, s.name AS student_name,
				       i.name AS instrument_name, t.name AS teacher_name
				FROM change_request cr JOIN lesson_schedule ls ON ls.id = cr.schedule_id
				JOIN enrollment e ON e.id = ls.enrollment_id JOIN student s ON s.id = e.student_id
				JOIN instrument i ON i.id = e.instrument_id JOIN teacher t ON t.id = ls.teacher_id
				JOIN account a ON a.id = t.account_id
				WHERE cr.status = 'PENDING' AND a.id = ? ORDER BY cr.old_start_at
				""", accountId(auth));
	}

	/** 指定IDが未回答の変更申請であることを条件に申請情報を取得します。 */
	private Map<String, Object> pendingRequest(long id) {
		return jdbc.queryForMap("""
				SELECT id, schedule_id, requested_by, new_start_at FROM change_request
				WHERE id = ? AND status = 'PENDING'
				""", id);
	}

	/** 対象予定を除き、指定時間帯に同じ講師の予定が重なるか判定します。 */
	private boolean hasTeacherConflict(long teacherId, String startAt, int duration, long excludedSchedule) {
		LocalDateTime start = LocalDateTime.parse(startAt, DATE_TIME);
		String endAt = start.plusMinutes(duration).format(DATE_TIME);
		return jdbc.queryForObject("""
				SELECT COUNT(*) FROM lesson_schedule
				WHERE teacher_id = ? AND status = 'SCHEDULED' AND id != ?
				  AND start_at < ? AND datetime(start_at, '+' || duration_min || ' minutes') > datetime(?)
				""", Integer.class, teacherId, excludedSchedule, endAt, startAt) > 0;
	}

	/** 生徒・楽器・講師情報を含む予定をIDで取得します。 */
	private Map<String, Object> schedule(long id) {
		return jdbc.queryForMap("""
				SELECT ls.*, e.student_id, s.name AS student_name, i.name AS instrument_name,
				       t.name AS teacher_name
				FROM lesson_schedule ls JOIN enrollment e ON e.id = ls.enrollment_id
				JOIN student s ON s.id = e.student_id JOIN instrument i ON i.id = e.instrument_id
				JOIN teacher t ON t.id = ls.teacher_id WHERE ls.id = ?
				""", id);
	}

	/** 生徒・楽器・講師情報を含む有効な受講コースをIDで取得します。 */
	private Map<String, Object> enrollment(long id) {
		return jdbc.queryForMap("""
				SELECT e.*, s.name AS student_name, i.name AS instrument_name, t.name AS teacher_name,
				       i.id AS instrument_id
				FROM enrollment e JOIN student s ON s.id = e.student_id
				JOIN instrument i ON i.id = e.instrument_id JOIN teacher t ON t.id = e.teacher_id
				WHERE e.id = ? AND e.active = 1
				""", id);
	}

	/** 管理者、担当講師、本人、紐づく保護者のいずれかであることを検証します。 */
	private void requireStudentAccess(long studentId, Authentication auth) {
		if (hasRole(auth, "ADMIN")) return;
		if (hasRole(auth, "TEACHER")) {
			int found = jdbc.queryForObject("""
					SELECT COUNT(*) FROM enrollment e JOIN teacher t ON t.id = e.teacher_id
					WHERE e.student_id = ? AND t.account_id = ?
					""", Integer.class, studentId, accountId(auth));
			if (found > 0) return;
		}
		if (visibleStudentIds(auth).contains(studentId)) return;
		throw new AccessDeniedException("You cannot access this student's information.");
	}

	/** 受講コースに対する管理者・主担当講師・本人・保護者のアクセス権を検証します。 */
	private void requireEnrollmentAccess(Map<String, Object> enrollment, Authentication auth) {
		if (hasRole(auth, "ADMIN")) return;
		if (hasRole(auth, "TEACHER")) {
			Long owner = ((Number) enrollment.get("teacher_id")).longValue();
			Long currentTeacher = jdbc.queryForObject("SELECT id FROM teacher WHERE account_id = ?",
					Long.class, accountId(auth));
			if (owner.equals(currentTeacher)) return;
		}
		if (visibleStudentIds(auth).contains(((Number) enrollment.get("student_id")).longValue())) return;
		throw new AccessDeniedException("You cannot access this course.");
	}

	/** 下書きの非公開と担当範囲を含め、レッスン記録の閲覧権限を検証します。 */
	private void requireLessonAccess(Map<String, Object> lesson, Authentication auth) {
		if (!hasRole(auth, "ADMIN") && !hasRole(auth, "TEACHER")
				&& !"PUBLISHED".equals(lesson.get("status"))) {
			throw new AccessDeniedException("Draft lessons are private.");
		}
		if (hasRole(auth, "ADMIN")) return;
		if (hasRole(auth, "TEACHER")) {
			requireEnrollmentAccess(enrollment(((Number) lesson.get("enrollment_id")).longValue()), auth);
			return;
		}
		requireStudentAccess(((Number) lesson.get("student_id")).longValue(), auth);
	}

	/** 予定に紐づく生徒への閲覧権限を検証します。 */
	private void requireScheduleAccess(Map<String, Object> schedule, Authentication auth) {
		requireStudentAccess(((Number) schedule.get("student_id")).longValue(), auth);
	}

	/** 生徒本人または保護者が閲覧できる生徒IDの一覧を返します。 */
	private List<Long> visibleStudentIds(Authentication auth) {
		if (hasRole(auth, "STUDENT")) {
			return jdbc.query("SELECT id FROM student WHERE account_id = ?", (rs, row) -> rs.getLong(1),
					accountId(auth));
		}
		if (hasRole(auth, "GUARDIAN")) {
			return jdbc.query("""
					SELECT s.id FROM guardian g JOIN guardian_student gs ON gs.guardian_id = g.id
					JOIN student s ON s.id = gs.student_id WHERE g.account_id = ?
					""", (rs, row) -> rs.getLong(1), accountId(auth));
		}
		return List.of();
	}

	/** 受講コースの生徒本人と紐づく保護者へ通知を作成します。 */
	private void notifyStudentAndGuardians(Map<String, Object> enrollment, String message, String link) {
		long studentId = ((Number) enrollment.get("student_id")).longValue();
		var recipients = jdbc.query("""
				SELECT account_id FROM student WHERE id = ? AND account_id IS NOT NULL
				UNION SELECT g.account_id FROM guardian g JOIN guardian_student gs ON gs.guardian_id = g.id
				WHERE gs.student_id = ?
				""", (rs, row) -> rs.getLong(1), studentId, studentId);
		recipients.forEach(id -> notifyAccount(id, message, link));
	}

	/** 有効な管理者と講師へ同じアプリ内通知を作成します。 */
	private void notifyStaff(String message, String link) {
		List<Long> recipients = jdbc.query("""
				SELECT id FROM account WHERE role IN ('ADMIN', 'TEACHER') AND active = 1
				""", (rs, row) -> rs.getLong(1));
		recipients.forEach(id -> notifyAccount(id, message, link));
	}

	/** 指定アカウントへの通知を保存し、トランザクション完了後のメール送信イベントを発行します。 */
	private void notifyAccount(long accountId, String message, String link) {
		jdbc.update("""
				INSERT INTO notification(account_id, type, message, link, created_at)
				VALUES (?, 'INFO', ?, ?, ?)
				""", accountId, message, link, JapanTime.now().format(DATE_TIME));
		events.publishEvent(new NotificationCreated(accountId, message, link));
	}

	/** ログイン中のメールアドレスから内部アカウントIDを取得します。 */
	private Long accountId(Authentication auth) {
		return jdbc.queryForObject("SELECT id FROM account WHERE email = ? COLLATE NOCASE", Long.class, auth.getName());
	}

	/** ログイン中の利用者が指定ロールを持つか判定します。 */
	private boolean hasRole(Authentication auth, String role) {
		return auth.getAuthorities().stream().anyMatch(authority -> authority.getAuthority().equals("ROLE_" + role));
	}

	/** フォーム項目の先頭値を返し、未送信の場合は空文字にします。 */
	private static String value(MultiValueMap<String, String> form, String key) {
		return form.getFirst(key) == null ? "" : form.getFirst(key);
	}

	/** フォーム項目を整数へ変換し、数値でなければ指定された既定値を返します。 */
	private static int integer(MultiValueMap<String, String> form, String key, int fallback) {
		return parseInt(value(form, key), fallback);
	}

	/** 文字列を整数へ変換し、数値でなければ指定された既定値を返します。 */
	private static int parseInt(String value, int fallback) {
		try {
			return Integer.parseInt(value);
		} catch (NumberFormatException ignored) {
			return fallback;
		}
	}

	/** 日時文字列がアプリの保存形式として解析できるか判定します。 */
	private static boolean isDateTime(String value) {
		try {
			LocalDateTime.parse(value, DATE_TIME);
			return true;
		} catch (DateTimeParseException exception) {
			return false;
		}
	}

	/** IDリストの末尾に追加値を付け、SQLパラメーター配列を作ります。 */
	private static List<Object> append(List<Long> ids, Object trailing) {
		List<Object> result = new ArrayList<>(ids);
		result.add(trailing);
		return result;
	}
}
