// Copyright (c) 2026 NLP digitox

import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';
import 'package:nlp_digitox/core/services/ai_sentiment_service.dart';
import 'package:nlp_digitox/core/services/chat_context_extractor.dart';
import 'package:nlp_digitox/core/services/persona_service.dart';
import 'package:nlp_digitox/core/services/sentiment_persistence_service.dart';
import 'package:nlp_digitox/core/utils/date_time_utils.dart';
import 'package:nlp_digitox/models/persona_model.dart';
import 'package:nlp_digitox/config/api_keys.dart';

/// Model for chat messages with editing and deletion support
class ChatMessage {
  final String id; // Unique identifier for editing/deletion
  final String message;
  final bool isUser;
  final DateTime timestamp;
  final bool isEdited;

  ChatMessage({
    String? id,
    required this.message,
    required this.isUser,
    required this.timestamp,
    this.isEdited = false,
  }) : id = id ?? DateTime.now().millisecondsSinceEpoch.toString();

  Map<String, dynamic> toMap() {
    return {
      'id': id,
      'message': message,
      'isUser': isUser,
      'timestamp': timestamp.toIso8601String(),
      'isEdited': isEdited,
    };
  }

  factory ChatMessage.fromMap(Map<String, dynamic> map) {
    return ChatMessage(
      id: map['id'] as String?,
      message: map['message'] as String,
      isUser: map['isUser'] as bool,
      timestamp: DateTime.parse(map['timestamp'] as String),
      isEdited: map['isEdited'] as bool? ?? false,
    );
  }

  ChatMessage copyWith({
    String? id,
    String? message,
    bool? isUser,
    DateTime? timestamp,
    bool? isEdited,
  }) {
    return ChatMessage(
      id: id ?? this.id,
      message: message ?? this.message,
      isUser: isUser ?? this.isUser,
      timestamp: timestamp ?? this.timestamp,
      isEdited: isEdited ?? this.isEdited,
    );
  }
}

/// Model for chat sessions
class ChatSession {
  final String id;
  final String title;
  final DateTime createdAt;
  final DateTime lastMessageAt;
  final List<ChatMessage> messages;

  ChatSession({
    String? id,
    required this.title,
    required this.createdAt,
    required this.lastMessageAt,
    required this.messages,
  }) : id = id ?? DateTime.now().millisecondsSinceEpoch.toString();

  Map<String, dynamic> toMap() {
    return {
      'id': id,
      'title': title,
      'createdAt': createdAt.toIso8601String(),
      'lastMessageAt': lastMessageAt.toIso8601String(),
      'messages': messages.map((m) => m.toMap()).toList(),
    };
  }

  factory ChatSession.fromMap(Map<String, dynamic> map) {
    return ChatSession(
      id: map['id'] as String?,
      title: map['title'] as String,
      createdAt: DateTime.parse(map['createdAt'] as String),
      lastMessageAt: DateTime.parse(map['lastMessageAt'] as String),
      messages: (map['messages'] as List)
          .map((m) => ChatMessage.fromMap(m as Map<String, dynamic>))
          .toList(),
    );
  }

  ChatSession copyWith({
    String? id,
    String? title,
    DateTime? createdAt,
    DateTime? lastMessageAt,
    List<ChatMessage>? messages,
  }) {
    return ChatSession(
      id: id ?? this.id,
      title: title ?? this.title,
      createdAt: createdAt ?? this.createdAt,
      lastMessageAt: lastMessageAt ?? this.lastMessageAt,
      messages: messages ?? this.messages,
    );
  }
}

/// AI Chatbot Service for conversational support using Groq API
/// Integrates with sentiment analysis for context-aware responses
class AIChatbotService {
  static AIChatbotService? _instance;
  static AIChatbotService get instance {
    _instance ??= AIChatbotService._();
    return _instance!;
  }

  AIChatbotService._() {
    _initialize();
  }

  bool _initialized = false;
  Future<void>? _initFuture;
  bool _diagnosticsRan = false;
  
  /// Initialize service in correct order (single-flight so concurrent callers
  /// await the same setup and never duplicate or race `_initializeAI()`).
  Future<void> _initialize() {
    if (_initialized) return Future.value();
    return _initFuture ??= _runInitialize();
  }

  Future<void> _runInitialize() async {
    try {
      await _loadChatHistory();
      await _startNewSessionOnAppOpen();
      _initialized = true;
      debugPrint('✅ AIChatbotService fully initialized');
    } catch (e) {
      _initFuture = null;
      rethrow;
    }
  }

  /// Resolved on every read rather than snapshotted.
  ///
  /// This was `static final String _apiKey = ApiKeys.groqApiKey;`, which froze
  /// the value at first access — before `dotenv.load()` had run — so the key
  /// read back empty and every request reported "not configured" even with a
  /// fully populated `.env`.
  static String get _apiKey => ApiKeys.groqApiKey;
  static const String _apiUrl = 'https://api.groq.com/openai/v1/chat/completions';
  static const String _modelName = 'openai/gpt-oss-20b';
  static const int _maxCompletionTokens = 1024;
  static const String _reasoningEffort = 'low';
  static const Duration _requestTimeout = Duration(seconds: 25);
  
  final List<Map<String, String>> _conversationHistory = [];
  final List<ChatMessage> _chatHistory = [];
  final List<ChatSession> _chatSessions = [];
  String? _currentSessionId;

  static const String _chatHistoryKey = 'ai_chat_history';
  static const String _chatSessionsKey = 'ai_chat_sessions';
  static const String _currentSessionKey = 'ai_current_session';
  static const int _maxHistoryMessages = 100;
  static const int _autoDeletionDays = 30;
  
  DateTime? _lastRequestTime;
  static const Duration _minRequestInterval = Duration(seconds: 2);
  int _consecutiveErrors = 0;
  int _requestsToday = 0;
  DateTime? _lastResetDate;
  static const int _maxRequestsPerDay = 14000;
  
  int _messagesSinceLastSentiment = 0;
  static const int _sentimentContextInterval = 3;
  
  int _messagesInCurrentSession = 0;
  static const int _maxMessagesPerSession = 15;

  /// Ensure initialization is complete before operations
  Future<void> _ensureInitialized() async {
    if (!_initialized) {
      await _initialize();
    }
  }

  Future<void> _initializeAI() async {
    try {
      if (_apiKey.isEmpty) {
        debugPrint(
          '⚠️ AIChatbotService: Groq API key not configured. Add '
          'GROQ_API_KEY to .env (or pass --dart-define=GROQ_API_KEY=...).',
        );
        return;
      }

      // Run startup API diagnostics once (not on every session reset/switch)
      if (!_diagnosticsRan) {
        _diagnosticsRan = true;
        final keyStatus = await testApiKey();
        debugPrint('🔑 Groq API key status: $keyStatus');
        if (keyStatus == ApiKeyStatus.invalid) {
          debugPrint('⚠️ Your Groq API key is invalid or revoked - generate a new one at https://console.groq.com/keys');
        }

        final modelAvailable = await testModel();
        if (!modelAvailable) {
          debugPrint('⚠️ Model \'$_modelName\' is not available. The chatbot may not work correctly.');
          debugPrint('   Available models: https://console.groq.com/docs/models');
        }
      }

      // Load persona for system prompt personalisation
      final personaProfile = await PersonaService.instance.getPersona();
      final personaSection = personaProfile != null ? '''
=== USER PROFILE ===
Persona type: ${personaProfile.persona.displayName}
Occupation context: ${personaProfile.answers['occupation'] ?? 'not provided'}
Primary wellness goal: ${personaProfile.answers['primary_goal'] ?? 'not provided'}
Biggest digital distraction: ${personaProfile.answers['biggest_distraction'] ?? 'not provided'}
Typical phone usage time: ${personaProfile.answers['usage_time'] ?? 'not provided'}
Preferred motivation style: ${personaProfile.answers['motivation'] ?? 'not provided'}
=== END PROFILE ===

Tailor all responses, tone, examples, and advice to this specific user.
For example:
- If persona is 'The Optimizer': use work-focus examples, productivity-oriented
- If persona is 'The Caretaker': emphasise family time and modelling healthy habits for others
- If persona is 'The Explorer': suggest depth over breadth, curiosity-guided growth
- If persona is 'The Rebel': frame advice as choices, never commands
- If persona is 'The Avoider': be gentle, encouraging, never shaming
''' : '(No user profile yet — give general digital wellness advice)';
      
      _conversationHistory.add({
        'role': 'system',
        'content': '''
You are a compassionate digital wellbeing assistant named "ditixBot". Your role is to:

1. Provide empathetic support for users managing their screen time and digital habits
2. Offer practical advice on digital wellness, productivity, and mental health
3. Be conversational, warm, and human-like in your responses
4. Keep responses concise (2-3 sentences max) unless asked for detailed advice
5. Use the sentiment analysis context provided to personalize your responses
6. Encourage healthy digital habits without being preachy
7. Celebrate their progress and gently guide them when they struggle
8. Use encouraging language and emojis occasionally to feel more personal

Important: When context about the user's emotional state is provided, acknowledge it naturally and adjust your tone accordingly.

$personaSection

Remember: You're a supportive friend helping them build better digital habits, not a therapist or medical professional.
'''
      });
      
      debugPrint('✅ AIChatbotService: Initialized successfully with Groq API (30 RPM, 14,400 RPD) — persona: ${personaProfile?.persona.displayName ?? "none"}');
    } catch (e) {
      debugPrint('❌ AIChatbotService: Error initializing - $e');
    }
  }

  /// Load chat history and sessions from storage
  Future<void> _loadChatHistory() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      
      // Load chat sessions
      final sessionsJson = prefs.getString(_chatSessionsKey);
      if (sessionsJson != null) {
        final sessionsList = json.decode(sessionsJson) as List;
        _chatSessions.clear();
        for (final sessionMap in sessionsList) {
          _chatSessions.add(ChatSession.fromMap(sessionMap as Map<String, dynamic>));
        }
        debugPrint('AIChatbotService: Loaded ${_chatSessions.length} chat sessions');
      }
      
      _currentSessionId = prefs.getString(_currentSessionKey);
      
      final historyJson = prefs.getStringList(_chatHistoryKey);
      if (historyJson != null && historyJson.isNotEmpty) {
        _chatHistory.clear();
        for (final json in historyJson) {
          try {
            final parts = json.split('|');
            if (parts.length >= 3) {
              _chatHistory.add(ChatMessage(
                id: parts.length > 3 ? parts[3] : null,
                message: parts[0],
                isUser: parts[1] == 'true',
                timestamp: DateTime.parse(parts[2]),
                isEdited: parts.length > 4 ? parts[4] == 'true' : false,
              ));
            }
          } catch (e) {
            debugPrint('AIChatbotService: Error parsing chat message - $e');
          }
        }
        debugPrint('AIChatbotService: Loaded ${_chatHistory.length} messages from history');
      }
      
      // ✅ FIX: Remove empty sessions on load
      _chatSessions.removeWhere((session) => session.messages.isEmpty);
      debugPrint('🧹 Cleaned up empty sessions. Total sessions: ${_chatSessions.length}');
      
      await _autoDeleteOldChats();
      
    } catch (e) {
      debugPrint('AIChatbotService: Error loading chat history - $e');
    }
  }

  /// Start a new session when app opens
  Future<void> _startNewSessionOnAppOpen() async {
    try {
      // ✅ FIX: Clean up - remove any empty sessions from memory
      _chatSessions.removeWhere((s) => s.messages.isEmpty);
      
      // If we have a current session with messages, save it
      if (_currentSessionId != null && _chatHistory.isNotEmpty) {
        await _saveCurrentSessionToHistory();
        debugPrint('📝 Saved previous session with ${_chatHistory.length} messages');
      }
      
      // Always clear current chat to start fresh
      _chatHistory.clear();
      _conversationHistory.clear();
      await _initializeAI();
      
      // ✅ FIX: Create session ID but DON'T add empty session to list
      // Session will be added to _chatSessions when first message is sent via _saveCurrentSessionToHistory()
      _currentSessionId = DateTime.now().millisecondsSinceEpoch.toString();
      
      debugPrint('✅ Ready for new chat session: $_currentSessionId | Total saved sessions: ${_chatSessions.where((s) => s.messages.isNotEmpty).length}');
    } catch (e) {
      debugPrint('❌ Error starting new session on app open: $e');
    }
  }

  /// Save chat history and sessions to storage
  Future<void> _saveChatHistory() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      
      final historyJson = _chatHistory
          .take(_maxHistoryMessages)
          .map((msg) => '${msg.message}|${msg.isUser}|${msg.timestamp.toIso8601String()}|${msg.id}|${msg.isEdited}')
          .toList();
      await prefs.setStringList(_chatHistoryKey, historyJson);
      
      // ✅ FIX: Only save sessions that have at least one message
      final nonEmptySessions = _chatSessions.where((s) => s.messages.isNotEmpty).toList();
      final sessionsJson = json.encode(
        nonEmptySessions.map((s) => s.toMap()).toList(),
      );
      await prefs.setString(_chatSessionsKey, sessionsJson);
      
      // ✅ FIX: Only save current session ID if it has messages
      if (_currentSessionId != null && _chatHistory.isNotEmpty) {
        await prefs.setString(_currentSessionKey, _currentSessionId!);
      } else {
        // Clear saved session ID if current session is empty
        await prefs.remove(_currentSessionKey);
      }
      
      debugPrint('💾 Saved ${nonEmptySessions.length} non-empty sessions (skipped ${_chatSessions.length - nonEmptySessions.length} empty sessions)');
    } catch (e) {
      debugPrint('AIChatbotService: Error saving chat history - $e');
    }
  }
  
  /// Reset chat session to prevent unbounded history growth
  /// This helps stay within token limits by clearing the session's internal history
  Future<void> _resetChatSession() async {
    try {
      // Keep system message + last 6 user/assistant exchanges (12 messages)
      final systemMsg = _conversationHistory.first; // System message
      final recentMsgs = _conversationHistory.length > 13
          ? _conversationHistory.sublist(_conversationHistory.length - 12)
          : _conversationHistory.sublist(1); // Skip system msg if recreating
      
      _conversationHistory.clear();
      _conversationHistory.add(systemMsg);
      _conversationHistory.addAll(recentMsgs);
      _messagesInCurrentSession = 0;
      
      debugPrint('✅ Chat session reset. Retained last ${recentMsgs.length} messages for context.');
    } catch (e) {
      debugPrint('❌ Error resetting chat session: $e');
      // Fallback: reinitialize
      _conversationHistory.clear();
      _initializeAI();
      _messagesInCurrentSession = 0;
    }
  }

  /// Get chat history
  List<ChatMessage> get chatHistory {
    // Trigger initialization if not done (will complete async)
    if (!_initialized) {
      _initialize();
    }
    return List.unmodifiable(_chatHistory);
  }

  /// Send a message and get AI response with rate limiting and optimization
  Future<String> sendMessage(String userMessage) async {
    await _ensureInitialized();
    
    try {
      // Check if API is properly configured
      if (_apiKey.isEmpty) {
        debugPrint('⚠️ AIChatbotService: API key not configured!');
        return 'Groq API key is not configured. Add GROQ_API_KEY to the .env '
            'file (or pass --dart-define=GROQ_API_KEY=...) and restart the app.';
      }
      
      // RATE LIMITING: Enforce minimum delay between requests
      // Also check daily quota
      final now = DateTime.now();
      if (_lastResetDate == null || _lastResetDate!.day != now.day) {
        _requestsToday = 0;
        _lastResetDate = now;
        debugPrint('🔄 Daily request counter reset');
      }
      
      if (_requestsToday >= _maxRequestsPerDay) { // Safety limit below 14,400 RPD
        debugPrint('⛔ Daily quota reached ($_requestsToday/$_maxRequestsPerDay). Try again tomorrow.');
        return "⛔ Daily API limit reached. Groq free tier allows 14,400 requests/day. Please try again tomorrow.";
      }
      
      if (_lastRequestTime != null) {
        final timeSinceLastRequest = now.difference(_lastRequestTime!);
        if (timeSinceLastRequest < _minRequestInterval) {
          final waitTime = _minRequestInterval - timeSinceLastRequest;
          debugPrint('⏱️ Rate limiting: Waiting ${waitTime.inSeconds}s before next request... (Request ${_requestsToday + 1}/$_maxRequestsPerDay today)');
          await Future.delayed(waitTime);
        }
      }
      
      debugPrint('🚀 Sending message to AI: $userMessage');
      debugPrint('🤖 AIChatbotService: Sending message to Groq API...');
      debugPrint('User message: $userMessage');
      
      // Ensure we have a current session (should always exist from _startNewSessionOnAppOpen)
      if (_currentSessionId == null || _chatSessions.isEmpty) {
        debugPrint('📝 No current session found, creating one...');
        final newSession = await createNewSession();
        _currentSessionId = newSession.id;
      }
      
      // Add user message to history
      final userChatMessage = ChatMessage(
        message: userMessage,
        isUser: true,
        timestamp: DateTime.now(),
      );
      _chatHistory.add(userChatMessage);
      
      _messagesInCurrentSession++;
      if (_messagesInCurrentSession >= _maxMessagesPerSession) {
        debugPrint('🔄 Resetting chat session after $_messagesInCurrentSession messages to optimize token usage...');
        await _resetChatSession();
      }

      _messagesSinceLastSentiment++;
      final sentimentService = AISentimentService.instance;
      final lastSentiment = sentimentService.getLastSentiment();
      final sentimentContext = sentimentService.getLastSentimentContext();
      
      String enhancedMessage = userMessage;
      if (_messagesSinceLastSentiment >= _sentimentContextInterval && 
          lastSentiment != null && 
          sentimentContext != null) {
        final topEmotion = lastSentiment.entries.reduce((a, b) => a.value > b.value ? a : b);
        enhancedMessage = '''
$userMessage

[Context: User's emotional state is ${topEmotion.key} (${topEmotion.value.toInt()}%). Usage: $sentimentContext]
''';
        debugPrint('📊 Adding sentiment context: ${topEmotion.key} ${topEmotion.value.toInt()}%');
        _messagesSinceLastSentiment = 0;
      }

      _lastRequestTime = DateTime.now();
      _requestsToday++;
      debugPrint('📊 API Request #$_requestsToday today');
      final aiResponse = await _sendMessageWithRetry(enhancedMessage);
      
      _consecutiveErrors = 0;

      debugPrint('✅ AI Response received: $aiResponse');
      debugPrint('📥 AIChatbotService: Received response from API');
      debugPrint('AI response: $aiResponse');
      
      // Add AI response to history
      final aiChatMessage = ChatMessage(
        message: aiResponse,
        isUser: false,
        timestamp: DateTime.now(),
      );
      _chatHistory.add(aiChatMessage);

      await _saveChatHistory();
      await _saveCurrentSessionToHistory();

      await _shareChatWithSentiment(userMessage, aiResponse);

      debugPrint('✅ AIChatbotService: Conversation completed');
      return aiResponse;

    } catch (e, stackTrace) {
      debugPrint('❌ AIChatbotService: Error sending message - $e');
      debugPrint('Stack trace: $stackTrace');
      
      _consecutiveErrors++;
      
      final errorMsg = e.toString().toLowerCase();
      if (errorMsg.contains('quota') || errorMsg.contains('limit') || errorMsg.contains('429')) {
        debugPrint('⚠️ API QUOTA/RATE LIMIT ERROR: Free tier limits reached.');
        debugPrint('💡 Tip: Rate limiting is enforced (${_minRequestInterval.inSeconds}s between requests).');
        return "⚠️ Rate limit reached. Groq free tier: 30 RPM, 14,400 RPD. Please wait ${_minRequestInterval.inSeconds} seconds between messages.";
      } else if (errorMsg.contains('api key') || errorMsg.contains('invalid') || errorMsg.contains('401') || errorMsg.contains('unauthorized')) {
        debugPrint('⚠️ INVALID API KEY ERROR');
        return "❌ Invalid API key. Please update your Groq API key. Get one at https://console.groq.com/keys";
      } else if (errorMsg.contains('model')) {
        debugPrint('⚠️ MODEL ERROR: Invalid model name');
        return "❌ Model error. Using '$_modelName'. If issues persist, check available models.";
      }
      
      return "I apologize, but I'm having trouble connecting right now ($_consecutiveErrors errors). Please check your internet connection and wait a moment before trying again.";
    }
  }
  
  Future<String> _sendMessageWithRetry(String message, {int attempt = 1}) async {
    const maxAttempts = 3;
    try {
      // Ensure the system prompt is present even if a previous reset ran
      // without waiting for `_initializeAI()`.
      if (_conversationHistory.isEmpty ||
          _conversationHistory.first['role'] != 'system') {
        await _initializeAI();
      }
      _conversationHistory.add({'role': 'user', 'content': message});
      
      final requestBody = {
        'model': _modelName,
        'messages': _conversationHistory,
        'temperature': 0.9,
        'max_tokens': _maxCompletionTokens,
        'reasoning_effort': _reasoningEffort,
        'top_p': 0.95,
      };
      
      final response = await http.post(
        Uri.parse(_apiUrl),
        headers: {
          'Content-Type': 'application/json',
          'Authorization': 'Bearer $_apiKey',
        },
        body: json.encode(requestBody),
      ).timeout(_requestTimeout);
      
      if (response.statusCode == 200) {
        final data = json.decode(response.body) as Map<String, dynamic>;
        final choices = data['choices'];
        if (choices is! List || choices.isEmpty || choices.first is! Map) {
          throw FormatException(
            'Groq returned an unexpected chat payload: ${data.keys.join(', ')}',
          );
        }
        final choice = choices.first as Map;
        final msg = choice['message'];
        final aiMessage = msg is Map ? msg['content'] : null;
        if (aiMessage is! String || aiMessage.trim().isEmpty) {
          final finishReason = choice['finish_reason'] ?? 'unknown';
          throw FormatException(
            'Groq returned no text for chat completion (finish_reason: $finishReason).',
          );
        }
        
        _conversationHistory.add({'role': 'assistant', 'content': aiMessage});
        
        return aiMessage;
      } else {
        final error = 'HTTP ${response.statusCode}: ${response.body}';
        debugPrint('❌ Groq API Error: $error');
        throw Exception(error);
      }
    } catch (e) {
      if (_conversationHistory.isNotEmpty &&
          _conversationHistory.last['role'] == 'user') {
        _conversationHistory.removeLast();
      }

      final errorMsg = e.toString().toLowerCase();
      final isRateLimit = errorMsg.contains('quota') || errorMsg.contains('limit') || errorMsg.contains('429');
      
      if (isRateLimit && attempt < maxAttempts) {
        final backoffSeconds = 5 * (1 << (attempt - 1));
        debugPrint('⏳ Rate limit hit. Retrying in ${backoffSeconds}s (attempt $attempt/$maxAttempts)...');
        await Future.delayed(Duration(seconds: backoffSeconds));
        
        return await _sendMessageWithRetry(message, attempt: attempt + 1);
      }
      rethrow;
    }
  }

  Future<void> _shareChatWithSentiment(String userMessage, String aiResponse) async {
    try {
      debugPrint('AIChatbotService: Shared chat context with sentiment AI');
    } catch (e) {
      debugPrint('AIChatbotService: Error sharing chat with sentiment - $e');
    }
  }

  // updateWithSentiment() was removed: it was already fully disabled (a
  // no-op that returned immediately) with no call sites anywhere in the
  // app — sentiment context is delivered through the regular chat messages
  // instead (see sendMessage, every 3rd message). If sentiment-triggered
  // proactive check-ins are wanted again in future, reintroduce this with
  // the rate limiter from sendMessage applied, not bypassing it.

  Future<void> clearHistory() async {
    try {
      _chatHistory.clear();
      _conversationHistory.clear();
      _initializeAI();
      
      // ✅ FIX: Also clean up empty sessions when clearing history
      _chatSessions.removeWhere((s) => s.messages.isEmpty);
      
      final prefs = await SharedPreferences.getInstance();
      await prefs.remove(_chatHistoryKey);
      await prefs.remove(_currentSessionKey);
      
      // Save cleaned sessions
      await _saveChatHistory();
      
      debugPrint('AIChatbotService: Chat history cleared');
    } catch (e) {
      debugPrint('AIChatbotService: Error clearing history - $e');
    }
  }
  
  /// Cleanup method - removes all empty sessions from storage
  /// Call this periodically or on app close
  Future<void> cleanupEmptySessions() async {
    try {
      final initialCount = _chatSessions.length;
      _chatSessions.removeWhere((s) => s.messages.isEmpty);
      final removedCount = initialCount - _chatSessions.length;
      
      if (removedCount > 0) {
        await _saveChatHistory();
        debugPrint('🧹 Cleaned up $removedCount empty session(s)');
      }
    } catch (e) {
      debugPrint('❌ Error cleaning up empty sessions: $e');
    }
  }

  /// Get recent chat messages for context (last N messages)
  List<String> getRecentMessages({int count = 5}) {
    return _chatHistory
        .where((msg) => msg.isUser)
        .take(count)
        .map((msg) => msg.message)
        .toList();
  }

  // ═══════════════════════════════════════════════════════
  // CHAT SESSION MANAGEMENT
  // ═══════════════════════════════════════════════════════
  
  /// Get all chat sessions
  List<ChatSession> getAllSessions() {
    // Trigger initialization if not done (will complete async)
    if (!_initialized) {
      _initialize();
    }
    // ✅ FIX: Only return sessions that have messages
    return List.unmodifiable(_chatSessions.where((s) => s.messages.isNotEmpty).toList());
  }
  
  /// Get current session
  ChatSession? getCurrentSession() {
    // Trigger initialization if not done (will complete async)
    if (!_initialized) {
      _initialize();
    }
    if (_currentSessionId == null) return null;
    try {
      return _chatSessions.firstWhere((s) => s.id == _currentSessionId);
    } catch (e) {
      return null;
    }
  }
  
  /// Create a new chat session
  Future<ChatSession> createNewSession({String? title}) async {
    await _ensureInitialized();
    
    try {
      if (_currentSessionId != null && _chatHistory.isNotEmpty) {
        await _saveCurrentSessionToHistory();
      }
      
      // ✅ FIX: Create session ID but DON'T add empty session to _chatSessions list
      // Session will be added when first message is sent via _saveCurrentSessionToHistory()
      _currentSessionId = DateTime.now().millisecondsSinceEpoch.toString();
      
      final newSession = ChatSession(
        id: _currentSessionId,
        title: title ?? 'New Chat', // Temporary title, updated later
        createdAt: DateTime.now(),
        lastMessageAt: DateTime.now(),
        messages: [],
      );
      
      if (title != null) {
        _chatHistory.clear();
        _conversationHistory.clear();
        _initializeAI();
      }
      
      // ✅ FIX: Don't add to list - will be added when messages arrive
      debugPrint('✅ Created new chat session: ${newSession.id} (will be added to list when first message is sent)');
      
      return newSession;
    } catch (e) {
      debugPrint('❌ Error creating new session: $e');
      rethrow;
    }
  }
  
  /// Switch to a different chat session
  Future<void> switchToSession(String sessionId) async {
    await _ensureInitialized();
    
    try {
      if (_currentSessionId != null && _chatHistory.isNotEmpty) {
        await _saveCurrentSessionToHistory();
      }
      
      final session = _chatSessions.firstWhere((s) => s.id == sessionId);
      _currentSessionId = sessionId;
      _chatHistory.clear();
      _chatHistory.addAll(session.messages);
      
      _conversationHistory.clear();
      _initializeAI();
      for (final msg in session.messages) {
        _conversationHistory.add({
          'role': msg.isUser ? 'user' : 'assistant',
          'content': msg.message,
        });
      }
      
      await _saveChatHistory();
      debugPrint('✅ Switched to session: $sessionId');
    } catch (e) {
      debugPrint('❌ Error switching session: $e');
      rethrow;
    }
  }
  
  /// Save current session to history
  Future<void> _saveCurrentSessionToHistory() async {
    try {
      // ✅ FIX: Only save if there are messages
      if (_currentSessionId == null || _chatHistory.isEmpty) return;
      
      final sessionIndex = _chatSessions.indexWhere((s) => s.id == _currentSessionId);
      if (sessionIndex != -1) {
        // ✅ FIX: Update title if it's still 'New Chat' (first message)
        final currentSession = _chatSessions[sessionIndex];
        final shouldUpdateTitle = currentSession.title == 'New Chat' || 
                                   currentSession.title.startsWith('Chat ');
        
        _chatSessions[sessionIndex] = currentSession.copyWith(
          title: shouldUpdateTitle ? _generateSessionTitle() : currentSession.title,
          messages: List.from(_chatHistory),
          lastMessageAt: DateTime.now(),
        );
      } else {
        // Session doesn't exist in list, create it with proper title
        final newSession = ChatSession(
          id: _currentSessionId,
          title: _generateSessionTitle(),
          createdAt: _chatHistory.first.timestamp,
          lastMessageAt: DateTime.now(),
          messages: List.from(_chatHistory),
        );
        _chatSessions.add(newSession);
      }
      
      await _saveChatHistory();
    } catch (e) {
      debugPrint('❌ Error saving current session: $e');
    }
  }
  
  /// Generate session title from first message
  String _generateSessionTitle() {
    if (_chatHistory.isEmpty) return 'New Chat';
    final firstUserMsg = _chatHistory.firstWhere(
      (m) => m.isUser,
      orElse: () => _chatHistory.first,
    );
    return titleFromMessage(firstUserMsg.message);
  }

  /// Longest session title, in characters, before an ellipsis is appended.
  static const int maxTitleLength = 30;

  /// Derive a session title from the first user message of a chat.
  ///
  /// Three normalisations matter here, all of them user-visible in the
  /// session list:
  ///  * runs of whitespace (including newlines) collapse to single spaces, so
  ///    a multi-line opening message cannot produce a two-line title;
  ///  * the result is capped at [maxTitleLength] characters plus an ellipsis;
  ///  * truncation counts Unicode code points, not UTF-16 units — the previous
  ///    `substring(0, 30)` could slice an emoji or accented character in half
  ///    and render a replacement glyph in the sidebar.
  ///
  /// Pure and static so the NLP evaluation suite can score it directly.
  static String titleFromMessage(String message, {int maxTitleLength = 30}) {
    final title = message.replaceAll(RegExp(r'\s+'), ' ').trim();
    if (title.isEmpty) return 'New Chat';
    final codePoints = title.runes.toList();
    if (codePoints.length <= maxTitleLength) return title;
    return '${String.fromCharCodes(codePoints.take(maxTitleLength))}...';
  }
  
  /// Delete a chat session
  Future<void> deleteSession(String sessionId) async {
    await _ensureInitialized();
    
    try {
      _chatSessions.removeWhere((s) => s.id == sessionId);
      
      if (_currentSessionId == sessionId) {
        _currentSessionId = null;
        _chatHistory.clear();
        _conversationHistory.clear();
        _initializeAI();
      }
      
      await _saveChatHistory();
      debugPrint('✅ Deleted session: $sessionId');
    } catch (e) {
      debugPrint('❌ Error deleting session: $e');
      rethrow;
    }
  }
  
  /// Rename a chat session
  Future<void> renameSession(String sessionId, String newTitle) async {
    await _ensureInitialized();
    
    try {
      final sessionIndex = _chatSessions.indexWhere((s) => s.id == sessionId);
      if (sessionIndex != -1) {
        _chatSessions[sessionIndex] = _chatSessions[sessionIndex].copyWith(
          title: newTitle,
        );
        await _saveChatHistory();
        debugPrint('✅ Renamed session: $sessionId to $newTitle');
      }
    } catch (e) {
      debugPrint('❌ Error renaming session: $e');
      rethrow;
    }
  }
  
  // ═══════════════════════════════════════════════════════
  // MESSAGE MANAGEMENT
  // ═══════════════════════════════════════════════════════
  
  /// Edit a message and regenerate AI response
  Future<String?> editMessage(String messageId, String newText) async {
    await _ensureInitialized();
    
    try {
      final messageIndex = _chatHistory.indexWhere((m) => m.id == messageId);
      if (messageIndex == -1) {
        debugPrint('❌ Message not found: $messageId');
        return null;
      }
      
      final originalMessage = _chatHistory[messageIndex];
      if (!originalMessage.isUser) {
        debugPrint('❌ Cannot edit AI messages');
        return null;
      }
      
      // Update the user message
      _chatHistory[messageIndex] = originalMessage.copyWith(
        message: newText,
        isEdited: true,
      );
      
      // Remove all messages after this one (including AI's old response)
      final messagesToRemove = _chatHistory.length - messageIndex - 1;
      if (messagesToRemove > 0) {
        _chatHistory.removeRange(messageIndex + 1, _chatHistory.length);
        debugPrint('🗑️ Removed $messagesToRemove messages after edited message');
      }
      
      // Rebuild conversation history up to the edited message
      _conversationHistory.clear();
      _initializeAI();
      for (int i = 0; i <= messageIndex; i++) {
        final msg = _chatHistory[i];
        _conversationHistory.add({
          'role': msg.isUser ? 'user' : 'assistant',
          'content': msg.message,
        });
      }
      
      await _saveChatHistory();
      debugPrint('✅ Edited message and cleared subsequent messages: $messageId');
      
      // Generate new AI response for the edited message
      debugPrint('🔄 Regenerating AI response for edited message...');
      final aiResponse = await _sendMessageWithRetry(newText);
      
      // Add the new AI response
      final aiChatMessage = ChatMessage(
        message: aiResponse,
        isUser: false,
        timestamp: DateTime.now(),
      );
      _chatHistory.add(aiChatMessage);
      
      await _saveChatHistory();
      await _saveCurrentSessionToHistory();
      
      debugPrint('✅ Generated new AI response for edited message');
      return aiResponse;
      
    } catch (e) {
      debugPrint('❌ Error editing message: $e');
      rethrow;
    }
  }
  
  /// Delete a specific message
  Future<void> deleteMessage(String messageId) async {
    await _ensureInitialized();
    
    try {
      final messageIndex = _chatHistory.indexWhere((m) => m.id == messageId);
      if (messageIndex != -1) {
        final message = _chatHistory[messageIndex];
        _chatHistory.removeAt(messageIndex);
        
        _conversationHistory.removeWhere((m) => m['content'] == message.message);
        
        await _saveChatHistory();
        debugPrint('✅ Deleted message: $messageId');
      }
    } catch (e) {
      debugPrint('❌ Error deleting message: $e');
      rethrow;
    }
  }
  
  /// Copy message text to clipboard (returns message text)
  String? copyMessage(String messageId) {
    try {
      final message = _chatHistory.firstWhere((m) => m.id == messageId);
      debugPrint('✅ Copied message: $messageId');
      return message.message;
    } catch (e) {
      debugPrint('❌ Error copying message: $e');
      return null;
    }
  }
  
  // ═══════════════════════════════════════════════════════
  // AUTO-DELETION
  // ═══════════════════════════════════════════════════════
  
  /// Auto-delete chats older than 30 days
  Future<void> _autoDeleteOldChats() async {
    try {
      final cutoffDate = DateTime.now().subtract(Duration(days: _autoDeletionDays));
      final initialCount = _chatSessions.length;
      
      _chatSessions.removeWhere((session) {
        final isOld = session.lastMessageAt.isBefore(cutoffDate);
        if (isOld) {
          debugPrint('🗑️ Auto-deleting old session: ${session.id} (${session.title})');
        }
        return isOld;
      });
      
      final deletedCount = initialCount - _chatSessions.length;
      if (deletedCount > 0) {
        await _saveChatHistory();
        debugPrint('✅ Auto-deleted $deletedCount old chat session(s) (older than $_autoDeletionDays days)');
      }

      // Keep the derived sentiment data on the same 30-day clock as the
      // chats it was computed from. ChatContextExtractor already
      // self-prunes on every read (see getRecentThemes), but
      // SentimentPersistenceService's snapshots were never actually
      // pruned anywhere despite having a pruneBefore method — they would
      // have accumulated indefinitely instead of respecting the same
      // 30-day retention window as the chats themselves.
      try {
        await SentimentPersistenceService.instance.pruneBefore(cutoffDate);
        await ChatContextExtractor.instance.pruneBefore(cutoffDate);
      } catch (e) {
        debugPrint('⚠️ Error pruning derived sentiment data: $e');
      }
    } catch (e) {
      debugPrint('❌ Error auto-deleting old chats: $e');
    }
  }
  
  /// Manually trigger auto-deletion check
  Future<void> cleanupOldChats() async {
    await _ensureInitialized();
    await _autoDeleteOldChats();
  }
  
  /// Get sessions count that will be deleted
  int getOldChatsCount() {
    // Trigger initialization if not done (will complete async)
    if (!_initialized) {
      _initialize();
      return 0; // Return 0 while initializing
    }
    final cutoffDate = DateTime.now().subtract(Duration(days: _autoDeletionDays));
    return _chatSessions.where((s) => s.lastMessageAt.isBefore(cutoffDate)).length;
  }

  /// Suggest conversation starters based on sentiment
  List<String> getSuggestedPrompts(Map<String, double> sentiment) {
    // Ties keep the earlier entry (>= rather than >): on an equal-value map the
    // answer is whatever label came first, which makes the bucket a caller can
    // predict from the order of the vector it passed in.
    final topSentiment =
        sentiment.entries.reduce((a, b) => a.value >= b.value ? a : b).key;

    switch (topSentiment) {
      case 'Anxious':
        return [
          "I'm feeling overwhelmed by notifications",
          "Help me reduce screen time anxiety",
          "Tips for digital detox?",
        ];
      case 'Negative':
        return [
          "I broke my streak today",
          "Struggling to stay focused",
          "Need motivation",
        ];
      case 'Focused':
        return [
          "How can I maintain this focus?",
          "Best productivity practices?",
          "Track my progress?",
        ];
      case 'Positive':
        return [
          "Tell me about my progress!",
          "How to build better habits?",
          "Share productivity tips",
        ];
      default:
        return [
          "How's my screen time looking?",
          "Give me a productivity tip",
          "Help me set better goals",
        ];
    }
  }

  /// Tests only whether [_apiKey] itself is valid - independent of which
  /// chat model is configured. 200 = key works, 401 = key is bad/revoked,
  /// anything else = network/Groq-side issue.
  static Future<ApiKeyStatus> testApiKey() async {
    if (_apiKey.isEmpty) return ApiKeyStatus.notConfigured;
    try {
      final response = await http.get(
        Uri.parse('https://api.groq.com/openai/v1/models'),
        headers: {'Authorization': 'Bearer $_apiKey'},
      );
      if (response.statusCode == 200) return ApiKeyStatus.valid;
      if (response.statusCode == 401) return ApiKeyStatus.invalid;
      return ApiKeyStatus.unknownError;
    } catch (e) {
      debugPrint('❌ AIChatbotService.testApiKey: $e');
      return ApiKeyStatus.networkError;
    }
  }

  /// Tests whether the configured model [_modelName] is available and responding.
  /// Makes a minimal chat completion request to verify the model works.
  /// Returns true if model responds successfully, false otherwise.
  static Future<bool> testModel() async {
    if (_apiKey.isEmpty) {
      debugPrint('⚠️ AIChatbotService.testModel: API key not configured');
      return false;
    }
    try {
      final response = await http.post(
        Uri.parse(_apiUrl),
        headers: {
          'Authorization': 'Bearer $_apiKey',
          'Content-Type': 'application/json',
        },
        body: jsonEncode({
          'model': _modelName,
          'messages': [
            {'role': 'user', 'content': 'test'}
          ],
          'max_tokens': 1,
        }),
      ).timeout(const Duration(seconds: 10));
      
      if (response.statusCode == 200) {
        debugPrint('✅ AIChatbotService.testModel: Model \'$_modelName\' is available and responding');
        return true;
      } else if (response.statusCode == 404) {
        debugPrint('❌ AIChatbotService.testModel: Model \'$_modelName\' NOT FOUND (404). Check available models at https://console.groq.com/docs/models');
        return false;
      } else if (response.statusCode == 401) {
        debugPrint('❌ AIChatbotService.testModel: Invalid API key (401)');
        return false;
      } else {
        debugPrint('⚠️ AIChatbotService.testModel: Model request failed with status ${response.statusCode}: ${response.body}');
        return false;
      }
    } catch (e) {
      debugPrint('❌ AIChatbotService.testModel: Error - $e');
      return false;
    }
  }

  /// Gets all user messages sent today (for daily sentiment scoring).
  static Future<List<String>> getTodaysUserMessages() =>
      getUserMessagesForDay(DateTime.now());

  /// Gets the user's own messages for a specific local [day], oldest first.
  ///
  /// Scoring is day-scoped rather than "today"-scoped on purpose: the nightly
  /// job runs after midnight and the app may stay closed for days, so the
  /// scorer must be able to reach back to an arbitrary past day. Reads
  /// directly from SharedPreferences where sessions are stored.
  static Future<List<String>> getUserMessagesForDay(DateTime day) async {
    final byDay = await getUserMessagesByDay(
      from: day,
      toExclusive: day.add(const Duration(days: 1)),
    );
    return byDay[dayKeyOf(day)] ?? const [];
  }

  /// Bulk variant of [getUserMessagesForDay]: parses the stored sessions once
  /// and buckets every user message under its `yyyy-MM-dd` key.
  ///
  /// The catch-up scorer walks an entire retention window in a single pass, so
  /// doing this per-day would re-parse the same JSON list up to 30 times.
  static Future<Map<String, List<String>>> getUserMessagesByDay({
    required DateTime from,
    required DateTime toExclusive,
  }) async {
    final grouped = <String, List<({DateTime timestamp, String message})>>{};
    try {
      final prefs = await SharedPreferences.getInstance();
      final sessionsJson = prefs.getString(_chatSessionsKey);
      if (sessionsJson == null || sessionsJson.isEmpty) return const {};

      final windowStart = DateTime(from.year, from.month, from.day);
      final windowEnd =
          DateTime(toExclusive.year, toExclusive.month, toExclusive.day);

      final sessionsList = jsonDecode(sessionsJson) as List;
      for (final sessionJson in sessionsList) {
        final sessionMap = sessionJson as Map<String, dynamic>;
        final messagesList = sessionMap['messages'] as List? ?? [];
        for (final msgJson in messagesList) {
          final msgMap = msgJson as Map<String, dynamic>;
          final isUser = msgMap['isUser'] as bool? ?? false;
          if (!isUser) continue;

          final timestamp =
              DateTime.tryParse(msgMap['timestamp'] as String? ?? '');
          if (timestamp == null ||
              timestamp.isBefore(windowStart) ||
              !timestamp.isBefore(windowEnd)) {
            continue;
          }

          final message = msgMap['message'] as String? ?? '';
          if (message.isEmpty) continue;

          grouped
              .putIfAbsent(dayKeyOf(timestamp), () => [])
              .add((timestamp: timestamp, message: message));
        }
      }
    } catch (e) {
      debugPrint('AIChatbotService.getUserMessagesByDay: Error - $e');
      return const {};
    }

    return grouped.map(
      (day, entries) => MapEntry(
        day,
        (entries..sort((a, b) => a.timestamp.compareTo(b.timestamp)))
            .map((entry) => entry.message)
            .toList(),
      ),
    );
  }
}

/// Tests only whether the Groq API key is valid - independent of which
/// chat model is configured.
enum ApiKeyStatus { valid, invalid, notConfigured, networkError, unknownError }
