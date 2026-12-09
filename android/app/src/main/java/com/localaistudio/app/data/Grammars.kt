package com.localaistudio.app.data

object BuiltInGrammars {
    // RFC-8259 JSON object grammar for structured output mode
    val JSON_OBJECT_GBNF: String = """
        root   ::= object
        value  ::= object | array | string | number | ("true" | "false" | "null") ws

        object ::=
          "{" ws (
                    string ":" ws value
            ("," ws string ":" ws value)*
          )? "}" ws

        array  ::=
          "[" ws (
                    value
            ("," ws value)*
          )? "]" ws

        string ::=
          "\"" (
            [^"\\\x7F\x00-\x1F] |
            "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4})
          )* "\"" ws

        number ::= ("-"? ([0-9] | [1-9] [0-9]{0,15})) ("." [0-9]+)? ([eE] [-+]? [0-9] [1-9]{0,15})? ws
        ws ::= | " " | "\n" [ \t]{0,20}
    """.trimIndent()

    val YES_NO_GBNF: String = """
        root ::= ("yes" | "no")
    """.trimIndent()

    val KEY_VALUE_LIST_GBNF: String = """
        root ::= line+
        line ::= key ": " value "\n"
        key  ::= [A-Za-z][A-Za-z0-9 _-]{1,30}
        value ::= [^\n]{1,160}
    """.trimIndent()
}
