package com.qbook.reader

import org.junit.Assert.*
import org.junit.Test

class QuestionShareTest {
    @Test fun sharesReferencedSetupWithoutLeakingItsAnswer() {
        val setup=UnitContent("setup","Setup","c","Shared cache configuration","question","answer",emptyList())
        val answer=UnitContent("answer","Answer","c","SECRET ANSWER","answer",null,emptyList())
        val question=UnitContent("q","Question","c","Repeat for address 0x10","question",null,emptyList(),listOf("setup"))
        val doc=Document(Book("id","Test","Author","Qbook"),emptyList(),mapOf("q" to question,"setup" to setup,"answer" to answer),listOf("q","setup"))
        for(option in ExplanationOption.entries) {
            val prompt=questionExplanationPrompt(doc,"q",option)
            assertTrue(prompt.contains(setup.markdown))
            assertFalse(prompt.contains(answer.markdown))
        }
        assertEquals("setup",readerPage(doc,"q","questions")!!.getJSONArray("context").getJSONObject(0).getString("id"))
    }
    @Test fun sharesOnlySelectedQuestionAndItsNotesWithoutSolution() {
        val book=Book("id","Test book","Author","Qbook")
        val first=UnitContent("q1","Question 1","c1","First question","question",null,emptyList())
        val current=UnitContent("q2","Question 2","c2","Explain $ x^2 $","question","a2",listOf("n2"))
        val answer=UnitContent("a2","Answer 2","c2","SECRET SOLUTION","answer",null,emptyList())
        val doc=Document(book,emptyList(),mapOf("q1" to first,"q2" to current,"a2" to answer),listOf("q1","q2"),mapOf("n2" to "Relevant note"))
        val prompt=questionExplanationPrompt(doc,"q2")
        assertTrue(prompt.contains("Question 2"))
        assertTrue(prompt.contains(current.markdown))
        assertTrue(prompt.contains("Relevant note"))
        assertTrue(prompt.contains("Clarify"))
        assertFalse(prompt.contains("First question"))
        assertFalse(prompt.contains("SECRET SOLUTION"))
        for(option in ExplanationOption.entries){
            val selected=questionExplanationPrompt(doc,"q2",option)
            assertTrue(selected.startsWith(option.instruction))
            assertEquals(option==ExplanationOption.SOLUTION,selected.contains("SECRET SOLUTION"))
        }
        assertTrue(questionExplanationPrompt(doc,"q1",ExplanationOption.SOLUTION).contains("No book answer is available"))
    }
}
