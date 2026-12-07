package com.example.quizmark.ui.main

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.quizmark.ui.main.account.AccountScreen
import com.example.quizmark.ui.main.account.AccountViewModel
import com.example.quizmark.ui.main.account.ProfileEditScreen
import com.example.quizmark.ui.main.exam.ExamScreen
import com.example.quizmark.ui.main.exam.addExam.CreateExamScreen
import com.example.quizmark.ui.main.exam.addExam.InputThptAnswersScreen
import com.example.quizmark.ui.main.exam.addExam.SetupAiExamScreen
import com.example.quizmark.ui.main.exam.addExam.SetupBasicExamScreen
import com.example.quizmark.ui.main.exam.addExam.SetupThptExamScreen
import com.example.quizmark.ui.main.exam.allExam.AllExamsScreen
import com.example.quizmark.ui.main.exam.editExam.EditAiAnswersScreen
import com.example.quizmark.ui.main.exam.editExam.EditBasicAnswersScreen
import com.example.quizmark.ui.main.exam.editExam.EditExamScreen
import com.example.quizmark.ui.main.exam.editExam.EditThptAnswersScreen
import com.example.quizmark.ui.main.exam.editExam.EditThptExamScreen
import com.example.quizmark.ui.main.exam.templateDownload.TemplateDetailScreen
import com.example.quizmark.ui.main.exam.templateDownload.TemplateListScreen
import com.example.quizmark.ui.main.examList.classroom.AddClassroomScreen
import com.example.quizmark.ui.main.examList.classroom.ClassroomDetailScreen
import com.example.quizmark.ui.main.examList.classroom.EditClassroomScreen
import com.example.quizmark.ui.main.examList.roster.AddRosterScreen
import com.example.quizmark.ui.main.examList.ExamListScreen
import com.example.quizmark.ui.main.examList.roster.AddStudentToRosterScreen
import com.example.quizmark.ui.main.examList.roster.EditRosterScreen
import com.example.quizmark.ui.main.examList.roster.RosterDetailScreen
import com.example.quizmark.ui.main.examList.student.AddStudentScreen
import com.example.quizmark.ui.main.examList.student.EditStudentScreen
import com.example.quizmark.ui.main.examList.student.ImportStudentScreen
import com.example.quizmark.ui.main.examList.student.PreviewImportScreen
import com.example.quizmark.ui.main.home.HomeScreen
import com.example.quizmark.ui.main.home.history.HistoryDetailScreen
import com.example.quizmark.ui.main.home.history.HistoryScreen
import com.example.quizmark.ui.main.home.statistics.StatisticsScreen
import com.example.quizmark.ui.main.scan.camera.AutoScanCameraScreen
import com.example.quizmark.ui.main.scan.camera.GradingViewModel
import com.example.quizmark.ui.main.scan.camera.ManualCaptureCameraScreen
import com.example.quizmark.ui.main.scan.camera.ScanResultScreen
import com.example.quizmark.ui.main.scan.ScanScreen
import com.example.quizmark.ui.main.scan.camera.ExamDetailScreen
import com.example.quizmark.ui.main.scan.camera.GradingState
import com.example.quizmark.ui.main.scan.library.GalleryScreen

import com.example.quizmark.ui.theme.DarkBlue
import com.example.quizmark.ui.theme.PrimaryDarkBlue

@Composable
fun MainScreen(onNavigateToLogin: () -> Unit,
               sharedAccountViewModel: AccountViewModel = hiltViewModel()) {
    val bottomNavController = rememberNavController()
    val sharedGradingViewModel: GradingViewModel = hiltViewModel()

    val navBackStackEntry by bottomNavController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val showBottomBar = currentRoute in listOf(
        BottomNavItem.Home.route,
        BottomNavItem.Exam.route,
        BottomNavItem.Scan.route,
        BottomNavItem.ExamList.route,
        BottomNavItem.Account.route
    )

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                CustomBottomNavigationBar(bottomNavController)
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.padding(paddingValues)) {
            val activity = LocalContext.current as? Activity

            NavHost(
                navController = bottomNavController,
                startDestination = BottomNavItem.Scan.route
            ) {
                composable(BottomNavItem.Home.route) {
                    BackHandler { activity?.finish() }
                    HomeScreen(
                        accountViewModel = sharedAccountViewModel,
                        onNavigateToScan = {
                            // Chuyển sang tab Quét và giữ nguyên trạng thái Backstack của BottomNav
                            bottomNavController.navigate(BottomNavItem.Scan.route) {
                                popUpTo(bottomNavController.graph.startDestinationId) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onNavigateToExam = {
                            // Chuyển sang tab Đề thi
                            bottomNavController.navigate(BottomNavItem.Exam.route) {
                                popUpTo(bottomNavController.graph.startDestinationId) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onNavigateToHistory = {
                            bottomNavController.navigate("history_screen")
                        },
                        onNavigateToStatistics = {
                            bottomNavController.navigate("statistics_screen")
                        }
                    )
                }
                composable(
                    route = "statistics_screen",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    StatisticsScreen(
                        onBackClick = { bottomNavController.popBackStack() },
                        onNavigateToScoreList = { rosterId, classId ->
                            bottomNavController.navigate("score_list_screen/$rosterId?classId=$classId")
                        }
                    )
                }
                composable(
                    route = "score_list_screen/{rosterId}?classId={classId}",
                    arguments = listOf(
                        navArgument("rosterId") { type = NavType.StringType },
                        navArgument("classId") {
                            type = NavType.StringType
                            defaultValue = "ALL"
                        }
                    ),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    com.example.quizmark.ui.main.home.statistics.ScoreListScreen(
                        onBackClick = { bottomNavController.popBackStack() },
                        onNavigateToDetail = { recordId ->
                            bottomNavController.navigate("history_detail/$recordId")
                        }
                    )
                }
                composable(
                    route = "history_screen",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    HistoryScreen(
                        onBackClick = { bottomNavController.popBackStack() },
                        onNavigateToDetail = { recordId ->
                            bottomNavController.navigate("history_detail/$recordId")
                        }
                    )
                }
                composable(
                    route = "history_detail/{recordId}",
                    arguments = listOf(navArgument("recordId") { type =NavType.StringType }),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    HistoryDetailScreen(
                        onBackClick = { bottomNavController.popBackStack() }
                    )
                }
                composable(BottomNavItem.Exam.route) {
                    BackHandler { activity?.finish() }
                    ExamScreen(
                        onNavigateToTemplates = { bottomNavController.navigate("template_list") },
                        onNavigateToCreateExam = { bottomNavController.navigate("create_exam") },
                        onNavigateToAllExams = { bottomNavController.navigate("all_exams") },
                        onNavigateToEditExam = { exam ->
                            val codesStr = exam.codes.joinToString(",")
                            val customQ = if (exam.templateId == 6) exam.questionCount else 0
                            bottomNavController.navigate("edit_exam/${exam.id}/${exam.name}/${exam.templateId}/$codesStr/$customQ")
                        }
                    )
                }
                composable(BottomNavItem.Scan.route) {
                    BackHandler { activity?.finish() }
                    ScanScreen(
                        // Nhận thêm templateId ở đây
                        onNavigateToCamera = { examId, rosterId, templateId ->
                            val safeRosterId = rosterId ?: "none"

                            // KIỂM TRA ĐIỀU KIỆN RẼ NHÁNH
                            if (templateId == 6) {
                                // Nếu là Phiếu AI -> Mở màn hình Chụp thủ công
                                bottomNavController.navigate("manual_capture_camera/$examId/$safeRosterId")
                            } else {
                                // Nếu là 5 Phiếu chuẩn -> Mở màn hình Quét tự động
                                bottomNavController.navigate("auto_scan_camera/$examId/$safeRosterId/$templateId")
                            }
                        },
                        onNavigateToGallery = { examId, rosterId, templateId ->
                            val route = if (rosterId != null) {
                                "gallery_screen/$examId/$templateId?rosterId=$rosterId"
                            } else {
                                "gallery_screen/$examId/$templateId"
                            }
                            bottomNavController.navigate(route)
                        }
                    )
                }
                composable(BottomNavItem.ExamList.route) {
                    BackHandler { activity?.finish() }
                    ExamListScreen(
                        onNavigateToAddClassroom = { bottomNavController.navigate("add_classroom") },
                        onNavigateToClassroomDetail = { classId ->
                            bottomNavController.navigate("classroom_detail/$classId")
                        },
                        onNavigateToAddRoster = { bottomNavController.navigate("add_roster") },
                        onNavigateToAddStudent = { bottomNavController.navigate("add_student") },
                        onNavigateToRosterDetail = { rosterId ->
                            bottomNavController.navigate("roster_detail/$rosterId")
                        },
                        onNavigateToEditStudent = { studentId -> bottomNavController.navigate("edit_student/$studentId") },
                        onNavigateToImportStudent = { bottomNavController.navigate("import_student") }
                    )
                }
                composable(BottomNavItem.Account.route) {
                    BackHandler { activity?.finish() }
                    AccountScreen(
                        viewModel = sharedAccountViewModel,
                        onNavigateToLogin = onNavigateToLogin,
                        onNavigateToEditProfile = {
                            bottomNavController.navigate("profile_edit")
                        },
                        onNavigateToPrivacy = {
                            bottomNavController.navigate("privacy_policy")
                        },
                        onNavigateToContact = {
                            bottomNavController.navigate("contact_support")
                        }
                    )
                }
                // MÀN HÌNH CHÍNH SÁCH BẢO MẬT
                composable(
                    route = "privacy_policy",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    com.example.quizmark.ui.main.account.PrivacyPolicyScreen(
                        onBackClick = { bottomNavController.popBackStack() }
                    )
                }

                // MÀN HÌNH LIÊN HỆ VÀ HỖ TRỢ
                composable(
                    route = "contact_support",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    com.example.quizmark.ui.main.account.ContactSupportScreen(
                        onBackClick = { bottomNavController.popBackStack() }
                    )
                }
                composable(
                    route = "profile_edit",
                    enterTransition = {
                        slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300))
                    },
                    exitTransition = {
                        slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300))
                    }
                ) {
                    ProfileEditScreen(
                        viewModel = sharedAccountViewModel,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "template_list",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    TemplateListScreen(
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToDownload = { templateId ->
                            bottomNavController.navigate("template_detail/$templateId")
                        }
                    )
                }

                composable(
                    route = "template_detail/{templateId}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1

                    TemplateDetailScreen(
                        templateId = templateId,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "create_exam",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    CreateExamScreen(
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToSetup = { templateId, examName, examCodes, customQuestionCount ->
                            val codesString = examCodes.joinToString(",")

                            if (templateId == 1) {
                                bottomNavController.navigate("setup_thpt_exam/$templateId/$examName/$codesString")
                            } else if (templateId == 6) {
                                bottomNavController.navigate("setup_ai_exam/$templateId/$examName/$codesString/$customQuestionCount")
                            } else {
                                bottomNavController.navigate("setup_basic_exam/$templateId/$examName/$codesString")
                            }
                        }
                    )
                }

                composable(
                    route = "setup_basic_exam/{templateId}/{examName}/{examCodesStr}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 2
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""

                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    SetupBasicExamScreen(
                        templateId = templateId,
                        examName = examName,
                        examCodes = examCodes,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamHome = {
                            bottomNavController.popBackStack(BottomNavItem.Exam.route, inclusive = false)
                        }
                    )
                }

                composable(
                    route = "setup_thpt_exam/{templateId}/{examName}/{examCodesStr}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    SetupThptExamScreen(
                        templateId = templateId,
                        examName = examName,
                        examCodes = examCodes,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToNext = { p1Q, p1S, p2Q, p3Q, p3S ->
                            bottomNavController.navigate("input_thpt_answers/$templateId/$examName/$p1Q/$p1S/$p2Q/$p3Q/$p3S/$examCodesStr")
                        }
                    )
                }

                composable(
                    route = "input_thpt_answers/{templateId}/{examName}/{p1Q}/{p1S}/{p2Q}/{p3Q}/{p3S}/{examCodesStr}"
                ) { backStackEntry ->
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val p1Q = backStackEntry.arguments?.getString("p1Q")?.toIntOrNull() ?: 0
                    val p1S = backStackEntry.arguments?.getString("p1S")?.toFloatOrNull() ?: 0f
                    val p2Q = backStackEntry.arguments?.getString("p2Q")?.toIntOrNull() ?: 0
                    val p3Q = backStackEntry.arguments?.getString("p3Q")?.toIntOrNull() ?: 0
                    val p3S = backStackEntry.arguments?.getString("p3S")?.toFloatOrNull() ?: 0f
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    InputThptAnswersScreen(
                        templateId = templateId,
                        examName = examName,
                        p1Q = p1Q,
                        p1S = p1S,
                        p2Q = p2Q,
                        p3Q = p3Q,
                        p3S = p3S,
                        examCodes = examCodes,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamHome = {
                            bottomNavController.popBackStack(BottomNavItem.Exam.route, inclusive = false)
                        }
                    )
                }

                composable(
                    route = "setup_ai_exam/{templateId}/{examName}/{examCodesStr}/{customQuestionCount}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 6
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val customQuestionCount = backStackEntry.arguments?.getString("customQuestionCount")?.toIntOrNull() ?: 0
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    SetupAiExamScreen(
                        templateId = templateId,
                        examName = examName,
                        examCodes = examCodes,
                        customQuestionCount = customQuestionCount,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamHome = {
                            bottomNavController.popBackStack(BottomNavItem.Exam.route, inclusive = false)
                        }
                    )
                }

                composable(
                    route = "all_exams",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right) }
                ) {
                    AllExamsScreen(
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToEditExam = { exam ->
                            val codesStr = exam.codes.joinToString(",")
                            val customQ = if (exam.templateId == 6) exam.questionCount else 0
                            bottomNavController.navigate("edit_exam/${exam.id}/${exam.name}/${exam.templateId}/$codesStr/$customQ")
                        }
                    )
                }

                composable(
                    route = "edit_exam/{examId}/{examName}/{templateId}/{examCodesStr}/{customQ}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val customQ = backStackEntry.arguments?.getString("customQ")?.toIntOrNull() ?: 0
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    EditExamScreen(
                        examId = examId,
                        initialExamName = examName,
                        templateId = templateId,
                        initialExamCodes = examCodes,
                        initialCustomQuestionCount = customQ,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToEditAnswers = { tempId, name, codes, qCount ->
                            val codesStr = codes.joinToString(",")
                            // Phân luồng điều hướng tùy theo loại phiếu
                            if (tempId == 1) {
                                bottomNavController.navigate("edit_thpt_exam/$examId/$name/$tempId/$codesStr")
                            } else if (tempId == 6) {
                                bottomNavController.navigate("edit_ai_answers/$examId/$name/$tempId/$codesStr/$qCount")
                            } else {
                                bottomNavController.navigate("edit_basic_answers/$examId/$tempId/$name/$codesStr")
                            }
                        },
                        onExamDeleted = {
                            bottomNavController.popBackStack()
                        }
                    )
                }

                composable(
                    route = "edit_basic_answers/{examId}/{templateId}/{examName}/{examCodesStr}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 2
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    EditBasicAnswersScreen(
                        examId = examId,
                        templateId = templateId,
                        examName = examName,
                        examCodes = examCodes,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamHome = {
                            bottomNavController.popBackStack(BottomNavItem.Exam.route, inclusive = false)
                        }
                    )
                }

                composable(
                    route = "edit_ai_answers/{examId}/{examName}/{templateId}/{examCodesStr}/{customQ}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 6
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val customQ = backStackEntry.arguments?.getString("customQ")?.toIntOrNull() ?: 0
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    EditAiAnswersScreen(
                        examId = examId,
                        templateId = templateId,
                        examName = examName,
                        examCodes = examCodes,
                        customQuestionCount = customQ,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamHome = {
                            bottomNavController.popBackStack(BottomNavItem.Exam.route, inclusive = false)
                        }
                    )
                }

                composable(
                    route = "edit_thpt_exam/{examId}/{examName}/{templateId}/{examCodesStr}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    EditThptExamScreen(
                        examId = examId,
                        templateId = templateId,
                        examName = examName,
                        examCodes = examCodes,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToNext = { p1Q, p1S, p2Q, p3Q, p3S ->
                            bottomNavController.navigate("edit_thpt_answers/$examId/$examName/$templateId/$p1Q/$p1S/$p2Q/$p3Q/$p3S/$examCodesStr")
                        }
                    )
                }

                composable(
                    route = "edit_thpt_answers/{examId}/{examName}/{templateId}/{p1Q}/{p1S}/{p2Q}/{p3Q}/{p3S}/{examCodesStr}"
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val examName = backStackEntry.arguments?.getString("examName") ?: ""
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1
                    val p1Q = backStackEntry.arguments?.getString("p1Q")?.toIntOrNull() ?: 0
                    val p1S = backStackEntry.arguments?.getString("p1S")?.toFloatOrNull() ?: 0f
                    val p2Q = backStackEntry.arguments?.getString("p2Q")?.toIntOrNull() ?: 0
                    val p3Q = backStackEntry.arguments?.getString("p3Q")?.toIntOrNull() ?: 0
                    val p3S = backStackEntry.arguments?.getString("p3S")?.toFloatOrNull() ?: 0f
                    val examCodesStr = backStackEntry.arguments?.getString("examCodesStr") ?: ""
                    val examCodes = examCodesStr.split(",").filter { it.isNotBlank() }

                    EditThptAnswersScreen(
                        examId = examId,
                        templateId = templateId,
                        examName = examName,
                        p1Q = p1Q,
                        p1S = p1S,
                        p2Q = p2Q,
                        p3Q = p3Q,
                        p3S = p3S,
                        examCodes = examCodes,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamHome = {
                            bottomNavController.popBackStack(BottomNavItem.Exam.route, inclusive = false)
                        }
                    )
                }

                composable(
                    route = "add_classroom",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    AddClassroomScreen(
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "classroom_detail/{classId}",
                    arguments = listOf(navArgument("classId") { type = NavType.StringType }),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val classId = backStackEntry.arguments?.getString("classId") ?: ""
                    ClassroomDetailScreen(
                        classId = classId,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToAddStudent = { id ->
                            bottomNavController.navigate("add_student?classId=$id")
                        },
                        onNavigateToImportStudent = { id ->
                            bottomNavController.navigate("import_student?classId=$id")
                        },
                        onNavigateToEditClassroom = { id ->
                            bottomNavController.navigate("edit_classroom/$id")
                        },
                        onNavigateToHistoryDetail = { recordId ->
                            bottomNavController.navigate("history_detail/$recordId")
                        }
                    )
                }

                composable(
                    route = "edit_classroom/{classId}",
                    arguments = listOf(navArgument("classId") { type = NavType.StringType }),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val classId = backStackEntry.arguments?.getString("classId") ?: ""
                    EditClassroomScreen(
                        classId = classId,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "add_roster",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, androidx.compose.animation.core.tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, androidx.compose.animation.core.tween(300)) }
                ) {
                    AddRosterScreen(
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "roster_detail/{rosterId}",
                    arguments = listOf(navArgument("rosterId") { type = NavType.StringType }),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val rosterId = backStackEntry.arguments?.getString("rosterId") ?: ""
                    RosterDetailScreen(
                        rosterId = rosterId,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToAddStudent = { id ->
                            bottomNavController.navigate("add_student_to_roster/$id")
                        },
                        onNavigateToEditRoster = { id ->
                            bottomNavController.navigate("edit_roster/$id")
                        }
                    )
                }

                // Màn hình Sửa danh sách thi
                composable(
                    route = "edit_roster/{rosterId}",
                    arguments = listOf(navArgument("rosterId") { type = NavType.StringType }),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val rosterId = backStackEntry.arguments?.getString("rosterId") ?: ""
                    EditRosterScreen(
                        rosterId = rosterId,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "add_student?classId={classId}",
                    arguments = listOf(
                        navArgument("classId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    ),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val preselectedClassId = backStackEntry.arguments?.getString("classId")
                    AddStudentScreen(
                        preselectedClassId = preselectedClassId,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "edit_student/{studentId}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val studentId = backStackEntry.arguments?.getString("studentId") ?: ""

                    EditStudentScreen(
                        studentId = studentId,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                // Khai báo màn hình Nhập File
                composable(
                    route = "import_student?classId={classId}",
                    arguments = listOf(
                        navArgument("classId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    ),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val preselectedClassId = backStackEntry.arguments?.getString("classId")
                    ImportStudentScreen(
                        preselectedClassId = preselectedClassId,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onFileSelected = { uri, classId ->
                            val encodedUri = java.net.URLEncoder.encode(uri.toString(), "UTF-8")
                            val cId = classId ?: "none"
                            bottomNavController.navigate("preview_import/$encodedUri/$cId")
                        }
                    )
                }

                // Khai báo màn hình Xem Trước File Excel
                composable(
                    route = "preview_import/{encodedUri}/{rosterId}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val encodedUri = backStackEntry.arguments?.getString("encodedUri") ?: ""
                    val fileUri = android.net.Uri.parse(java.net.URLDecoder.decode(encodedUri, "UTF-8"))
                    val rawRosterId = backStackEntry.arguments?.getString("rosterId")
                    val rosterId = if (rawRosterId == "none") null else rawRosterId

                    PreviewImportScreen(
                        fileUri = fileUri,
                        rosterId = rosterId,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToExamList = {
                            if (!bottomNavController.popBackStack("import_student?classId={classId}", inclusive = true)) {
                                bottomNavController.popBackStack(BottomNavItem.ExamList.route, inclusive = false)
                            }
                        }
                    )
                }

                composable(
                    route = "add_student_to_roster/{rosterId}",
                    arguments = listOf(navArgument("rosterId") { type = NavType.StringType }),
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) { backStackEntry ->
                    val rosterId = backStackEntry.arguments?.getString("rosterId") ?: return@composable

                    AddStudentToRosterScreen(
                        rosterId = rosterId,
                        onNavigateBack = { bottomNavController.popBackStack() }
                    )
                }

                composable(
                    route = "auto_scan_camera/{examId}/{rosterId}/{templateId}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Down, tween(300)) }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val rawRosterId = backStackEntry.arguments?.getString("rosterId")
                    val rosterId = if (rawRosterId == "none") null else rawRosterId
                    // 2. Lấy templateId từ đường dẫn (nếu lỗi mặc định là 1)
                    val templateId = backStackEntry.arguments?.getString("templateId")?.toIntOrNull() ?: 1

                    AutoScanCameraScreen(
                        examId = examId,
                        rosterId = rosterId,
                        templateId = templateId,
                        viewModel = sharedGradingViewModel,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToResult = {
                            bottomNavController.navigate("scan_result") {
                                popUpTo("auto_scan_camera/{examId}/{rosterId}/{templateId}") {
                                    inclusive = true
                                }
                            }
                        }
                    )
                }

                composable(route = "scan_result") {
                    val gradingState by sharedGradingViewModel.gradingState.collectAsState()

                    if (gradingState is GradingState.Success) {
                        val resultData = (gradingState as GradingState.Success).result

                        ScanResultScreen(
                            studentName = resultData.studentName,
                            sbd = resultData.sbd,
                            examCode = resultData.examCode,
                            score = resultData.score,
                            correctCount = resultData.correctCount,
                            wrongCount = resultData.wrongCount,
                            blankCount = resultData.blankCount,
                            totalQuestions = resultData.totalQuestions,
                            processedImage = resultData.processedImage,
                            originalImagePath = resultData.originalImagePath,
                            onViewDetailsClick = {
                                bottomNavController.navigate("exam_detail")
                            },
                            onNextScanClick = {
                                val nextTemplateId = sharedGradingViewModel.getCurrentTemplateId()
                                val nextExamId = sharedGradingViewModel.getCurrentExamId()
                                val nextRosterId = sharedGradingViewModel.getCurrentRosterId() ?: "none"
                                sharedGradingViewModel.resetState()
                                if (!nextExamId.isNullOrBlank() && nextTemplateId == com.example.quizmark.data.model.AI_TEMPLATE_ID) {
                                    bottomNavController.navigate("manual_capture_camera/$nextExamId/$nextRosterId") {
                                        popUpTo("scan_result") { inclusive = true }
                                    }
                                } else if (!nextExamId.isNullOrBlank()) {
                                    bottomNavController.navigate("auto_scan_camera/$nextExamId/$nextRosterId/$nextTemplateId") {
                                        popUpTo("scan_result") { inclusive = true }
                                    }
                                } else {
                                    bottomNavController.popBackStack()
                                }
                            },
                            onBackClick = {
                                sharedGradingViewModel.resetState()
                                bottomNavController.popBackStack()
                            },
                            onSaveResult = {
                                sharedGradingViewModel.saveCurrentResult()
                            },
                            onOpenScoreListClick = {
                                val targetRosterId = sharedGradingViewModel.getCurrentRosterId() ?: "NONE"
                                sharedGradingViewModel.resetState()
                                bottomNavController.navigate("score_list_screen/$targetRosterId")
                            }
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = DarkBlue)
                        }
                    }
                }

                // Màn chụp thủ công (AI)
                composable(
                    route = "manual_capture_camera/{examId}/{rosterId}",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Down, tween(300)) }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val rawRosterId = backStackEntry.arguments?.getString("rosterId")
                    val rosterId = if (rawRosterId == "none") null else rawRosterId

                    ManualCaptureCameraScreen(
                        examId = examId,
                        rosterId = rosterId,
                        viewModel = sharedGradingViewModel,
                        onNavigateBack = { bottomNavController.popBackStack() },
                        onNavigateToResult = {
                            bottomNavController.navigate("scan_result") {
                                popUpTo("manual_capture_camera/{examId}/{rosterId}") {
                                    inclusive = true
                                }
                            }
                        }
                    )
                }

                composable(
                    route = "gallery_screen/{examId}/{templateId}?rosterId={rosterId}",
                    arguments = listOf(
                        navArgument("examId") { type = NavType.StringType },
                        navArgument("templateId") { type = NavType.IntType },
                        navArgument("rosterId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    ),
                    enterTransition = {
                        slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300))
                    },
                    exitTransition = {
                        slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300))
                    }
                ) { backStackEntry ->
                    val examId = backStackEntry.arguments?.getString("examId") ?: ""
                    val templateId = backStackEntry.arguments?.getInt("templateId") ?: 1
                    val rosterId = backStackEntry.arguments?.getString("rosterId")

                    GalleryScreen(
                        examId = examId,
                        rosterId = rosterId,
                        templateId = templateId,
                        onBackClick = { bottomNavController.popBackStack() },
                        onNavigateToScan = {
                            bottomNavController.navigate(BottomNavItem.Scan.route) {
                                popUpTo(BottomNavItem.Scan.route) {
                                    inclusive = false
                                }
                            }
                        },
                        onNavigateToScoreList = { targetRosterId ->
                            bottomNavController.navigate("score_list_screen/$targetRosterId")
                        }
                    )
                }

                // MÀN HÌNH CHI TIẾT TỪNG CÂU (BẤM VÀO CON MẮT)
                composable(
                    route = "exam_detail",
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(300)) },
                    exitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(300)) }
                ) {
                    val gradingState by sharedGradingViewModel.gradingState.collectAsState()

                    if (gradingState is GradingState.Success) {
                        val resultData = (gradingState as GradingState.Success).result

                        ExamDetailScreen(
                            studentName = resultData.studentName,
                            sbd = resultData.sbd,
                            examCode = resultData.examCode,
                            score = resultData.score,
                            correctCount = resultData.correctCount,
                            wrongCount = resultData.wrongCount,
                            blankCount = resultData.blankCount,
                            totalQuestions = resultData.totalQuestions,
                            isThpt = resultData.templateId == 1,
                            questions = resultData.detailedQuestions,
                            onBackClick = { bottomNavController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CustomBottomNavigationBar(navController: NavHostController) {
    val items = listOf(
        BottomNavItem.Home,
        BottomNavItem.Exam,
        BottomNavItem.Scan,
        BottomNavItem.ExamList,
        BottomNavItem.Account
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 16.dp, spotColor = Color.LightGray)
            .background(Color.White)
            // Android 15+ vẽ app tràn ra sau thanh điều hướng hệ thống. Máy dùng 3 nút (◁ ○ ≡) sẽ bị
            // các nút đó đè lên nhãn → chừa chỗ cho thanh điều hướng (nền trắng vẫn kéo xuống tận đáy).
            .navigationBarsPadding()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { item ->
            val isSelected = currentRoute == item.route
            val isScanButton = item == BottomNavItem.Scan
            val hasCircleAndBlueBg = isSelected && isScanButton

            val interactionSource = remember { MutableInteractionSource() }
            val isPressed by interactionSource.collectIsPressedAsState()

            val targetScale = when {
                isPressed -> 1.1f
                isSelected && isScanButton -> 1.12f
                isSelected && !isScanButton -> 1.2f
                else -> 1.0f
            }
            val scale by animateFloatAsState(targetValue = targetScale, label = "scale")

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null
                    ) {
                        navController.navigate(item.route) {
                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .size(44.dp)
                        .shadow(
                            elevation = if (hasCircleAndBlueBg) 8.dp else 0.dp,
                            shape = CircleShape,
                            spotColor = PrimaryDarkBlue,
                            ambientColor = PrimaryDarkBlue
                        )
                        .background(
                            color = if (hasCircleAndBlueBg) DarkBlue else Color.Transparent,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = item.iconResId),
                        contentDescription = stringResource(id = item.titleResId),
                        tint = if (hasCircleAndBlueBg) Color.White else if (isSelected) DarkBlue else Color.Gray,
                        modifier = Modifier.size(if (item == BottomNavItem.ExamList) 32.dp else 24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(id = item.titleResId),
                    fontSize = 11.sp,
                    color = if (isSelected) DarkBlue else Color.Gray,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
