USE [SmartNewsDB];
GO

SET XACT_ABORT ON;

BEGIN TRY
    BEGIN TRANSACTION;

    /* Remove only the existing CHECK constraint on NewsArticle.Status. */
    DECLARE @sql NVARCHAR(MAX) = N'';

    SELECT @sql = @sql
        + N'ALTER TABLE dbo.NewsArticle DROP CONSTRAINT '
        + QUOTENAME(cc.name) + N';'
    FROM sys.check_constraints AS cc
    WHERE cc.parent_object_id = OBJECT_ID(N'dbo.NewsArticle')
      AND (
          cc.parent_column_id = COLUMNPROPERTY(
              OBJECT_ID(N'dbo.NewsArticle'), 'Status', 'ColumnId'
          )
          OR cc.name = N'CK_NewsArticle_Status'
      );

    IF LEN(@sql) > 0
        EXEC sys.sp_executesql @sql;

    ALTER TABLE dbo.NewsArticle WITH CHECK
    ADD CONSTRAINT CK_NewsArticle_Status
    CHECK ([Status] IN ('Draft', 'Pending', 'Published', 'Rejected'));

    COMMIT TRANSACTION;
END TRY
BEGIN CATCH
    IF @@TRANCOUNT > 0
        ROLLBACK TRANSACTION;
    THROW;
END CATCH;
GO

SELECT ArticleId, Title, Status
FROM dbo.NewsArticle
ORDER BY ArticleId;
