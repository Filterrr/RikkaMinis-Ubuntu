package com.openminis.app.project

import com.openminis.app.ProductionSources
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/** 直接执行 DAO 声明的 SQL，别在测试里另抄一份看着相同的查询骗自己。 */
class ProjectSessionQueryTest {
    private lateinit var db: Connection

    @Before fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("CREATE TABLE projects(id TEXT PRIMARY KEY, name TEXT, archived_at INTEGER, updated_at INTEGER)")
            st.execute("CREATE TABLE sessions(id TEXT PRIMARY KEY, project_id TEXT, parent_session_id TEXT, updated_at INTEGER)")
            st.execute("INSERT INTO projects VALUES('empty','Same',NULL,30),('p1','Same',NULL,20),('archived','Old',1,10)")
            st.execute("INSERT INTO sessions VALUES('a','p1',NULL,20),('b','p1',NULL,10),('other','empty',NULL,30),('child','p1','a',40),('loose',NULL,NULL,50)")
        }
    }

    @After fun tearDown() = db.close()

    private fun query(method: String): String {
        val dao = ProductionSources.read("data/db/ProjectDao.kt")
        return Regex("@Query\\(\"([^\"]+)\"\\)\\s+(?:suspend\\s+)?fun\\s+${Regex.escape(method)}\\(")
            .find(dao)?.groupValues?.get(1) ?: error("DAO SQL missing for $method")
    }

    private fun members(projectId: String): List<String> = db.prepareStatement(query("observeRootSessionsInProject")).use { st ->
        st.setString(1, projectId)
        st.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString("id")) } }
    }

    @Test fun `members contain only the selected project's roots ordered by most recent`() {
        assertEquals(listOf("a", "b"), members("p1"))
        assertEquals(listOf("other"), members("empty"))
        assertEquals(emptyList<String>(), members("missing"))
    }

    @Test fun `joining moving and deleting a member changes the next result`() {
        db.createStatement().use { it.execute("UPDATE sessions SET project_id='p1' WHERE id='other'") }
        assertEquals(listOf("other", "a", "b"), members("p1"))
        db.createStatement().use { it.execute("UPDATE sessions SET project_id=NULL WHERE id='a'") }
        assertEquals(listOf("other", "b"), members("p1"))
        db.createStatement().use { it.execute("DELETE FROM sessions WHERE id='b'") }
        assertEquals(listOf("other"), members("p1"))
    }

    @Test fun `active project query includes a newly created project with no members and omits archived`() {
        db.createStatement().use { st ->
            st.execute("INSERT INTO projects VALUES('brand-new','Empty',NULL,60)")
            st.executeQuery(query("observeActive")).use { rs ->
                val ids = buildList { while (rs.next()) add(rs.getString("id")) }
                assertEquals(listOf("brand-new", "empty", "p1"), ids)
            }
        }
        assertEquals(emptyList<String>(), members("brand-new"))
    }

    @Test fun `session query does not require messages or pins and safely binds the project id`() {
        assertEquals(listOf("a", "b"), members("p1"))
        assertEquals(emptyList<String>(), members("p1' OR 1=1 --"))
    }
}
