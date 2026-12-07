package com.formagent.api;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class WorkspaceAccessFilterTest {
    @Test void roles() {
        assertTrue(WorkspaceAccessFilter.allowed("designer","POST","/api/forms/publish"));
        assertFalse(WorkspaceAccessFilter.allowed("collector","POST","/api/forms/publish"));
        assertTrue(WorkspaceAccessFilter.allowed("collector","POST","/api/tasks"));
        assertTrue(WorkspaceAccessFilter.allowed("collector","POST","/api/tasks/id/retry"));
        assertFalse(WorkspaceAccessFilter.allowed("viewer","POST","/api/tasks/id/review"));
        assertTrue(WorkspaceAccessFilter.allowed("reviewer","POST","/api/tasks/id/review"));
        assertFalse(WorkspaceAccessFilter.allowed("reviewer","GET","/api/admin/audit"));
        assertTrue(WorkspaceAccessFilter.allowed("admin","GET","/api/admin/audit"));
    }
}
