try {
    db.adminCommand({ replSetGetStatus: 1 });
} catch (error) {
    if (error.code !== 94) throw error;
    const result = rs.initiate({ _id: "bookstore", members: [{ _id: 0, host: "mongo:27017" }] });
    if (!result.ok) throw new Error(result.errmsg);
}
